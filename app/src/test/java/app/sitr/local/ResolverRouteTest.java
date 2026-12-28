package app.sitr.local;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.DnsResolver;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.CancellationSignal;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowConnectivityManager;
import org.robolectric.shadows.ShadowNetwork;
import org.robolectric.shadows.ShadowNetworkCapabilities;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;

import static org.junit.Assert.*;

/** Exercise NetworkProbe.run itself. No actual network, VPN, or protected socket is used. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 36}, shadows = {
        ResolverRouteTest.Route.class, ResolverRouteTest.Resolver.class, ResolverRouteTest.Links.class,
        ResolverRouteTest.Connections.class})
public class ResolverRouteTest {
    private static final String HOST = "family-filter-dns.cleanbrowsing.org";
    private static Network wifi, active, other;
    private static NetworkCapabilities vpnCaps;
    private static String dns;
    private static boolean privateActive, split;
    private enum Fault { NONE, NO_BODY, TRUNCATED, LOGIN, TLS, REDIRECT, HANDOFF, DNS_CHANGED, TRANSIENT, BLOCKED }
    private static volatile Fault fault;
    private static Set<String> fetched;
    private static LinkProperties links;
    private static NetworkCapabilities caps;
    private static ConnectivityManager.NetworkCallback monitor;
    private static boolean bypass, swap;
    private static Set<String> queried;
    private Context app;

    @Implements(ConnectivityManager.class)
    public static class Route extends ShadowConnectivityManager {
        @Implementation @Override protected Network getActiveNetwork() { return active; }

        @Implementation @Override protected Network[] getAllNetworks() {
            return split ? new Network[]{wifi, other} : new Network[]{wifi};
        }

        @Implementation @Override protected LinkProperties getLinkProperties(Network network) {
            return network.equals(wifi) ? links : null;
        }

        @Implementation @Override protected NetworkCapabilities getNetworkCapabilities(Network network) {
            return network.equals(wifi) ? caps : network.equals(other) ? vpnCaps : null;
        }
        @Implementation @Override protected void registerDefaultNetworkCallback(
                ConnectivityManager.NetworkCallback callback) {
            monitor = callback;
            callback.onAvailable(active);
        }

        @Implementation @Override protected void unregisterNetworkCallback(
                ConnectivityManager.NetworkCallback callback) {
            if (monitor == callback) monitor = null;
        }
    }

    @Implements(LinkProperties.class)
    public static class Links {
        @Implementation protected boolean isPrivateDnsActive() { return privateActive; }
        @Implementation protected String getPrivateDnsServerName() { return dns; }
    }

    @Implements(Network.class)
    public static class Connections extends ShadowNetwork {
        @Implementation protected URLConnection openConnection(URL url) {
            return new Page(url);
        }
    }

    private static final class Page extends HttpsURLConnection {
        private final boolean google;

        Page(URL url) {
            super(url);
            google = "www.google.com".equals(url.getHost());
        }

        @Override public int getResponseCode() throws IOException {
            assertTrue(getConnectTimeout() > 0 && getConnectTimeout() <= 4000);
            assertTrue(getReadTimeout() > 0 && getReadTimeout() <= 4000);
            assertFalse(getUseCaches());
            assertFalse(getInstanceFollowRedirects());
            assertEquals("https", url.getProtocol());
            fetched.add(url.toString());
            if (google) {
                assertEquals("bytes=0-2047", getRequestProperty("Range"));
                if (fault == Fault.NO_BODY) return 204;
                if (fault == Fault.TLS) throw new javax.net.ssl.SSLHandshakeException("bad certificate");
                if (fault == Fault.HANDOFF) {
                    active = ShadowNetwork.newInstance(702);
                    monitor.onLost(wifi);
                }
                if (fault == Fault.DNS_CHANGED) dns = null;
                if (fault == Fault.TRANSIENT) {
                    dns = null;
                    monitor.onLinkPropertiesChanged(wifi, links);
                    dns = HOST;
                }
                if (fault == Fault.BLOCKED) monitor.onBlockedStatusChanged(wifi, true);
                return 206;
            }
            return fault == Fault.REDIRECT ? 302 : 200;
        }

        @Override public String getContentType() { return "text/plain; charset=utf-8"; }
        @Override public InputStream getInputStream() {
            String text = google ? "User-agent: *\n" + (fault == Fault.TRUNCATED ? "" : "x".repeat(2048))
                    : fault == Fault.LOGIN ? "login" : "success\n";
            return new ByteArrayInputStream(text.getBytes(StandardCharsets.US_ASCII));
        }
        @Override public void disconnect() { }
        @Override public boolean usingProxy() { return false; }
        @Override public void connect() { }
        @Override public String getCipherSuite() { return "TLS"; }
        @Override public Certificate[] getServerCertificates() { return null; }
        @Override public Certificate[] getLocalCertificates() { return null; }
    }
    @Implements(DnsResolver.class)
    public static class Resolver {
        @Implementation protected static DnsResolver getInstance() {
            return Shadow.newInstanceOf(DnsResolver.class);
        }

        @Implementation protected void rawQuery(Network network, String domain, int dnsClass, int type,
                int flags, Executor executor, CancellationSignal signal, DnsResolver.Callback<byte[]> callback) {
            assertEquals("Resolver must stay on the default network", wifi, network);
            assertEquals(DnsResolver.CLASS_IN, dnsClass);
            int noCache = DnsResolver.FLAG_NO_CACHE_LOOKUP | DnsResolver.FLAG_NO_CACHE_STORE;
            assertEquals(noCache, flags & noCache);
            assertNotNull(signal);
            assertFalse(signal.isCanceled());
            assertNotNull(monitor);
            assertTrue(queried.add(domain + ":" + type));
            int rcode = domain.equals("badexample.com") && !(bypass && type == 28) ? 3 : 0;
            byte[] packet = response(domain, type, rcode);
            if (swap && queried.size() == 2) {
                active = ShadowNetwork.newInstance(702);
                monitor.onLost(wifi);
                monitor.onAvailable(active);
            }
            executor.execute(() -> callback.onAnswer(packet, rcode));
        }
    }

    private static byte[] response(String domain, int type, int rcode) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeShort(893);
            out.writeShort(0x8180 | rcode);
            out.writeShort(1);
            out.writeShort(rcode == 0 ? 1 : 0);
            out.writeInt(0);
            for (String label : domain.split("\\.")) {
                out.writeByte(label.length());
                out.writeBytes(label);
            }
            out.writeByte(0);
            out.writeShort(type);
            out.writeShort(1);
            if (rcode == 0) {
                boolean google = domain.equals("www.google.com");
                boolean youtube = domain.equals("www.youtube.com");
                byte last = (byte)(google ? 120 : 119);
                byte[] address;
                if (type == 1) {
                    address = google || youtube ? new byte[]{(byte)216, (byte)239, 38, last}
                            : new byte[]{(byte)142, (byte)251, (byte)155, 4};
                } else {
                    address = google || youtube ? new byte[]{32, 1, 72, 96, 72, 2, 0, 50, 0, 0, 0, 0, 0, 0, 0, last}
                            : new byte[]{32, 1, 72, 96, 7, 5, 0, 0, 0, 0, 0, 0, 0, 0, 0, 7};
                }
                out.writeShort(0xc00c);
                out.writeShort(type);
                out.writeShort(1);
                out.writeInt(60);
                out.writeShort(address.length);
                out.write(address);
            }
            return bytes.toByteArray();
        } catch (IOException impossible) { throw new AssertionError(impossible); }
    }

    @Before public void network() {
        app = RuntimeEnvironment.getApplication();
        wifi = active = ShadowNetwork.newInstance(701);
        other = ShadowNetwork.newInstance(703);
        vpnCaps = ShadowNetworkCapabilities.newInstance();
        ShadowNetworkCapabilities tunnel = Shadow.extract(vpnCaps);
        tunnel.addTransportType(NetworkCapabilities.TRANSPORT_VPN);
        links = new LinkProperties();
        caps = ShadowNetworkCapabilities.newInstance();
        ShadowNetworkCapabilities fake = Shadow.extract(caps);
        fake.addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
        dns = HOST;
        privateActive = true;
        split = false;
        fault = Fault.NONE;
        fetched = java.util.concurrent.ConcurrentHashMap.newKeySet();
        fake.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        fake.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        queried = new HashSet<>();
        bypass = swap = false;
        monitor = null;
    }

    @After public void cleanup() {
        wifi = active = other = null;
        vpnCaps = null;
        caps = null;
        links = null;
        monitor = null;
        queried = null;
    }

    private NetworkProbe.Result runProbe() throws Exception { return runProbe(false); }

    private NetworkProbe.Result runProbe(boolean activating) throws Exception {
        queried.clear();
        fetched.clear();
        FutureTask<NetworkProbe.Result> work = new FutureTask<>(() ->
                activating ? NetworkProbe.runProtected(app, wifi) : NetworkProbe.run(app, wifi));
        new Thread(work, "test-default-dns").start();
        NetworkProbe.Result result = work.get(16, TimeUnit.SECONDS);
        assertNull("Probe must unregister its network callback", monitor);
        return result;
    }

    @Test public void onlyActiveFilterWithCorrectAnswersAndTwoHttpsPagesPasses() throws Exception {
        assertTrue(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI));
        assertTrue(links.isPrivateDnsActive());
        assertEquals(HOST, links.getPrivateDnsServerName());
        assertEquals(NetworkProbe.PASS, runProbe(true).verdict);
        assertEquals(Set.of("https://www.google.com/robots.txt", "https://detectportal.firefox.com/success.txt"), fetched);
        assertEquals(8, queried.size());
        assertTrue(queried.contains("www.youtube.com:1"));
        assertTrue(queried.contains("www.youtube.com:28"));
        assertTrue(queried.contains("badexample.com:1"));
        assertTrue(queried.contains("badexample.com:28"));
        bypass = true;
        assertEquals(NetworkProbe.FAIL, runProbe().verdict);
        assertEquals(8, queried.size());
        assertEquals(HOST, links.getPrivateDnsServerName());
        assertEquals(wifi, active);
        assertTrue(fetched.isEmpty());
    }

    @Test public void correctAnswersCannotSubstituteForActiveProvider() throws Exception {
        dns = "other.example";
        assertEquals(NetworkProbe.UNKNOWN, runProbe().verdict);
        dns = HOST;
        privateActive = false;
        assertEquals(NetworkProbe.UNKNOWN, runProbe().verdict);
        assertTrue(fetched.isEmpty());
    }

    @Test public void externalOrSplitVpnCannotVerify() throws Exception {
        split = true;
        assertEquals(NetworkProbe.UNKNOWN, runProbe(true).verdict);
        assertTrue(queried.isEmpty());
        split = false;
        ShadowNetworkCapabilities fake = Shadow.extract(caps);
        fake.addTransportType(NetworkCapabilities.TRANSPORT_VPN);
        assertEquals(NetworkProbe.UNKNOWN, runProbe().verdict);
        assertTrue(queried.isEmpty());
    }

    @Test public void failedTlsRedirectTruncationAndLoginCannotPass() throws Exception {
        for (Fault failure : new Fault[]{Fault.NO_BODY, Fault.TRUNCATED, Fault.LOGIN, Fault.REDIRECT, Fault.TLS}) {
            fault = failure;
            NetworkProbe.Result result = runProbe();
            assertEquals(failure.toString(), NetworkProbe.UNKNOWN, result.verdict);
            assertEquals(8, queried.size());
            assertFalse(fetched.isEmpty());
        }
    }

    @Test public void changeDuringHttpsInvalidatesSuccess() throws Exception {
        for (Fault failure : new Fault[]{Fault.BLOCKED, Fault.DNS_CHANGED, Fault.TRANSIENT, Fault.HANDOFF}) {
            fault = failure;
            dns = HOST;
            assertEquals(failure.toString(), NetworkProbe.UNKNOWN, runProbe(true).verdict);
            assertEquals(2, fetched.size());
        }
    }

    @Test public void independentWarningBelongsOnlyToTheCheckedRouteAndExpires() {
        RouteChecks checks = RouteChecks.of(app);
        RouteChecks.Route first = checks.route();
        assertFalse(checks.independentAnswerOn(first));
        checks.noteIndependentAnswer(first);
        assertTrue(checks.independentAnswerOn(checks.route()));
        active = ShadowNetwork.newInstance(702);
        assertFalse(checks.independentAnswerOn(checks.route()));
        checks.noteIndependentAnswer(first);
        active = wifi;
        assertFalse(checks.independentAnswerOn(first));
        checks.noteIndependentAnswer(first);
        assertTrue(checks.independentAnswerOn(first));
        org.robolectric.shadows.ShadowSystemClock.advanceBy(RouteChecks.MAX_AGE, TimeUnit.MILLISECONDS);
        assertFalse(checks.independentAnswerOn(first));
    }

    @Test public void networkSwapInvalidatesResults() throws Exception {
        swap = true;
        assertEquals(NetworkProbe.UNKNOWN, runProbe().verdict);
        assertEquals(2, queried.size());
        assertNotEquals(wifi, active);
    }

    @Test public void disconnectedAndCaptiveNetworksNeverPass() throws Exception {
        active = null;
        assertEquals(NetworkProbe.UNKNOWN, runProbe().verdict);
        assertTrue(queried.isEmpty());
        active = wifi;
        ShadowNetworkCapabilities fake = Shadow.extract(caps);
        fake.removeCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        assertEquals(NetworkProbe.UNKNOWN, runProbe().verdict);
        assertTrue(queried.isEmpty());
        fake.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        fake.addCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL);
        assertEquals(NetworkProbe.UNKNOWN, runProbe().verdict);
        assertTrue(queried.isEmpty());
    }
}
