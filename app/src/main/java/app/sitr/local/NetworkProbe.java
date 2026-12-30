package app.sitr.local;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.DnsResolver;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.CancellationSignal;
import android.os.Looper;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Non-cached system DNS and bounded HTTPS checks on the current default network. */
public final class NetworkProbe {
    public static final int UNKNOWN = 0, PASS = 1, FAIL = 2;
    // rawQuery explicitly accepts a combination of flags. The SDK's IntDef omits
    // flag=true. ResolverRouteTest checks both bits on every query on API 29/36.
    @android.annotation.SuppressLint("WrongConstant")
    private static final int FLAGS = DnsResolver.FLAG_NO_CACHE_LOOKUP | DnsResolver.FLAG_NO_CACHE_STORE;
    private static final long LIMIT = TimeUnit.SECONDS.toNanos(10);

    public static final class Result {
        public final int verdict;
        public final String detail;

        private Result(int verdict, String detail) {
            this.verdict = verdict;
            this.detail = detail;
        }
    }

    enum Test {
        CONTROL4("example.com", 1), CONTROL6("example.com", 28),
        BLOCK4("badexample.com", 1), BLOCK6("badexample.com", 28),
        GOOGLE4("www.google.com", 1), GOOGLE6("www.google.com", 28),
        YOUTUBE("www.youtube.com", 1), YOUTUBE6("www.youtube.com", 28);

        final String host;
        final int type;
        Test(String host, int type) { this.host = host; this.type = type; }
    }

    enum Answer { ADDRESS, STRICT, MODERATE, MIXED, ABSENT, EMPTY, ERROR, FAMILY_SINK }

    private static final Result CHANGED = new Result(UNKNOWN, "تغيّرت الشبكة أثناء الاختبار. أعد الفحص.");
    private static final Result INCOMPLETE = new Result(UNKNOWN, "لم تصل كل إجابات DNS. تحقّق من اتصالك بالإنترنت وأعد الفحص.");

    private static final Result VIA_VPN = new Result(UNKNOWN,
            "يوجد اتصال VPN قد يستخدم خادمًا مختلفًا. لا يمكن تأكيد الحجب أثناء تشغيله.");
    private static final Result WEB_FAILED = new Result(UNKNOWN,
            "وصلت إجابات الحجب، لكن لم نتمكّن من تحميل صفحتَي الاختبار عبر اتصال آمن. افحص التصفّح وأعد المحاولة.");
    private static final Result NO_FILTER = new Result(UNKNOWN,
            "لم يتصل الهاتف بخادم الحجب المشفّر على هذه الشبكة. تحقّق من الاتصال أو جرّب شبكة أخرى.");
    private static final Result UNVALIDATED = new Result(UNKNOWN,
            "لم يؤكّد أندرويد وصول هذه الشبكة إلى الإنترنت. تحقّق من الاتصال وأعد الفحص.");
    private static final Result CAPTIVE = new Result(UNKNOWN,
            "أكمل تسجيل الدخول لشبكة الواي فاي ثم أعد الفحص.");

    private NetworkProbe() {}

    // Two diagnostics may overlap briefly (activation and the background monitor).
    // Bound both the number of connections and time charged to the calling worker.
    private static final ThreadPoolExecutor WEB = new ThreadPoolExecutor(
            0, 4, 10, TimeUnit.SECONDS, new SynchronousQueue<>(), task -> {
                Thread worker = new Thread(task, "Sitr-HTTPS");
                worker.setDaemon(true);
                return worker;
            });

    private static boolean readPage(Network path, boolean google) {
        HttpsURLConnection probe = null;
        try {
            URL url = new URL(google ? "https://www.google.com/robots.txt" :
                    "https://detectportal.firefox.com/success.txt");
            // Keep the OS trust store, TLS checks and hostname verification in place.
            probe = (HttpsURLConnection) path.openConnection(url);
            probe.setConnectTimeout(4000);
            probe.setReadTimeout(4000);
            probe.setInstanceFollowRedirects(false);
            probe.setUseCaches(false);
            probe.setRequestProperty("Accept-Encoding", "identity");
            probe.setRequestProperty("Cache-Control", "no-cache");
            probe.setRequestProperty("Connection", "close");
            if (google) probe.setRequestProperty("Range", "bytes=0-2047");
            int status = probe.getResponseCode();
            if (status != 200 && !(google && status == 206)) return false;
            String contentType = probe.getContentType();
            if (contentType == null || !"text/plain".equalsIgnoreCase(contentType.split(";", 2)[0].trim())) {
                return false;
            }
            // Force an actual transfer, not merely DNS, a TCP handshake, or a status 204.
            byte[] data = new byte[google ? 2048 : 10];
            int n = 0;
            try (InputStream body = probe.getInputStream()) {
                while (n < data.length && !Thread.currentThread().isInterrupted()) {
                    int count = body.read(data, n, data.length - n);
                    if (count <= 0) break;
                    n += count;
                }
            }
            if (Thread.currentThread().isInterrupted()) return false;
            String content = new String(data, 0, n, StandardCharsets.US_ASCII);
            if (google) return n == data.length && content.regionMatches(true, 0, "user-agent:", 0, 11);
            return content.equals("success\n") || content.equals("success\r\n") || content.equals("success");
        } catch (IOException | RuntimeException unavailable) {
            return false;
        } finally {
            if (probe != null) probe.disconnect();
        }
    }

    private static boolean hasInternet(Network path, long start) throws InterruptedException {
        Future<Boolean> google = null, mozilla = null;
        try {
            google = WEB.submit(() -> readPage(path, true));
            mozilla = WEB.submit(() -> readPage(path, false));
            return google.get(LIMIT - (System.nanoTime() - start), TimeUnit.NANOSECONDS)
                    && mozilla.get(LIMIT - (System.nanoTime() - start), TimeUnit.NANOSECONDS);
        } catch (ExecutionException | TimeoutException | RejectedExecutionException unavailable) {
            return false;
        } finally {
            if (google != null) google.cancel(true);
            if (mozilla != null) mozilla.cancel(true);
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean anyVpn(ConnectivityManager cm) {
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    && !DnsVpnService.owns(cm,n)) return true;
        }
        return false;
    }

    private static RouteChecks.Route snapshot(ConnectivityManager cm, Network network) {
        return new RouteChecks.Route(network, cm.getNetworkCapabilities(network), cm.getLinkProperties(network));
    }

    private static ConnectivityManager.NetworkCallback watchRoute(RouteChecks.Route baseline, AtomicBoolean stale) {
        Network expected = baseline.network;
        return new ConnectivityManager.NetworkCallback() {
            @Override public void onLost(Network network) {
                if (expected.equals(network)) stale.set(true);
            }
            @Override public void onAvailable(Network network) {
                if (!expected.equals(network)) stale.set(true);
            }
            @Override public void onBlockedStatusChanged(Network network, boolean blocked) {
                if (expected.equals(network) && blocked) stale.set(true);
            }
            @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                if (!baseline.sameTransport(new RouteChecks.Route(network, caps, null))) stale.set(true);
            }
            @Override public void onLinkPropertiesChanged(Network network, LinkProperties links) {
                if (!expected.equals(network) || !baseline.sameLinks(links)) stale.set(true);
            }
        };
    }

    /** Worker only. Never follow a handoff onto another network during approval. */
    public static Result runProtected(Context context, Network expected) {
        return run(context, expected, true);
    }

    public static Result run(Context context, Network expected) {
        return run(context, expected, false);
    }

    private static Result run(Context context, Network expected, boolean activating) {
        if (expected == null) return new Result(UNKNOWN, "لا توجد شبكة نشطة للفحص.");
        if (Looper.myLooper() == Looper.getMainLooper()) return INCOMPLETE;
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        if (cm == null) return INCOMPLETE;
        Test[] tests = Test.values();
        CancellationSignal[] tasks = new CancellationSignal[tests.length];
        AtomicBoolean stale = new AtomicBoolean();
        ConnectivityManager.NetworkCallback monitor = null;
        boolean registered = false;
        try {
            RouteChecks.Route before;
            for (int i = 0; ; i++) {
                if (!expected.equals(cm.getActiveNetwork())) return CHANGED;
                before = snapshot(cm, expected);
                if (before.vpn && !DnsVpnService.owns(cm,expected)) return VIA_VPN;
                if (before.captive) return CAPTIVE;
                if (!activating || i == 16 || ((before.privateDns || before.vpn) && before.validated)) break;
                Thread.sleep(250);
            }
            if (!before.validated) return UNVALIDATED;
            if (activating && !before.privateDns && !before.vpn) return NO_FILTER;
            if (anyVpn(cm)) return VIA_VPN;
            long start = System.nanoTime();
            monitor = watchRoute(before, stale);
            cm.registerDefaultNetworkCallback(monitor);
            registered = true;
            CountDownLatch ready = new CountDownLatch(tests.length);
            AtomicReferenceArray<byte[]> replies = new AtomicReferenceArray<>(tests.length);
            int[] codes = new int[tests.length];
            DnsResolver resolver = DnsResolver.getInstance();
            for (Test test : tests) {
                if (stale.get() || !expected.equals(cm.getActiveNetwork())) return CHANGED;
                int i = test.ordinal();
                tasks[i] = new CancellationSignal();
                resolver.rawQuery(expected, test.host, DnsResolver.CLASS_IN, test.type, FLAGS,
                        Runnable::run, tasks[i], new DnsResolver.Callback<byte[]>() {
                            @Override public void onAnswer(byte[] wire, int rcode) {
                                codes[i] = rcode;
                                replies.set(i, wire);
                                ready.countDown();
                            }

                            @Override public void onError(DnsResolver.DnsException error) {
                                ready.countDown();
                            }
                        });
            }
            long left = LIMIT - (System.nanoTime() - start);
            if (left > 0) ready.await(left, TimeUnit.NANOSECONDS);
            if (stale.get() || !expected.equals(cm.getActiveNetwork())
                    || !before.matches(snapshot(cm, expected))) return CHANGED;
            Answer[] answers = new Answer[tests.length];
            for (Test test : tests) {
                int i = test.ordinal();
                answers[i] = parse(test, replies.get(i), codes[i]);
            }
            Result sample = classify(answers, !stale.get() && expected.equals(cm.getActiveNetwork()));
            if (sample.verdict != PASS) return sample;
            if (before.vpn ? !DnsVpnService.owns(cm,expected) : !before.privateDns) return NO_FILTER;
            if (!hasInternet(expected, start)) return WEB_FAILED;
            if (stale.get() || !expected.equals(cm.getActiveNetwork()) || System.nanoTime() - start >= LIMIT
                    || !before.matches(snapshot(cm, expected))) return CHANGED;
            if (anyVpn(cm)) return VIA_VPN;
            return sample;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return INCOMPLETE;
        } catch (RuntimeException unavailable) {
            return INCOMPLETE;
        } finally {
            for (CancellationSignal task : tasks) if (task != null) {
                try { task.cancel(); } catch (RuntimeException ignored) {}
            }
            if (registered) {
                try { cm.unregisterNetworkCallback(monitor); } catch (RuntimeException ignored) {}
            }
        }
    }

    static Result classify(Answer[] answers, boolean sameNetwork) {
        if (!sameNetwork) return CHANGED;
        if (answers == null || answers.length != Test.values().length) return INCOMPLETE;
        Answer blocked4 = answers[Test.BLOCK4.ordinal()], blocked6 = answers[Test.BLOCK6.ordinal()];
        // A definite address on either path is useful even if a different probe timed out.
        if (addressReturned(blocked4) || addressReturned(blocked6)) {
            return new Result(FAIL, "لم يُحجب نطاق الاختبار على الشبكة الحالية. أعد الفحص.");
        }
        for (Answer answer : answers) if (answer == null || answer == Answer.ERROR) return INCOMPLETE;
        if (answers[Test.CONTROL4.ordinal()] != Answer.ADDRESS ||
                answers[Test.CONTROL6.ordinal()] != Answer.ADDRESS) return INCOMPLETE;
        if (blocked4 != Answer.ABSENT || blocked6 != Answer.ABSENT) return INCOMPLETE;
        Answer google4 = answers[Test.GOOGLE4.ordinal()], google6 = answers[Test.GOOGLE6.ordinal()];
        if (google4 == Answer.ABSENT || google6 == Answer.ABSENT ||
                google4 == Answer.EMPTY || google6 == Answer.EMPTY) return INCOMPLETE;
        if (google4 != Answer.STRICT || google6 != Answer.STRICT) {
            return new Result(FAIL, "حُجب نطاق الاختبار، لكننا لم نتأكد من تفعيل البحث الآمن في Google.");
        }
        Answer yt = answers[Test.YOUTUBE.ordinal()], yt6 = answers[Test.YOUTUBE6.ordinal()];
        if (yt == Answer.ABSENT || yt == Answer.EMPTY || yt6 == Answer.ABSENT || yt6 == Answer.EMPTY)
            return INCOMPLETE;
        if (yt != Answer.MODERATE || yt6 != Answer.MODERATE) {
            return new Result(FAIL, "حُجب نطاق الاختبار، لكن لم نتحقّق من التقييد المعتدل ليوتيوب على الفلتر العائلي.");
        }
        return new Result(PASS, "حُجب نطاق الاختبار. أكّد فحص DNS البحث الآمن في Google والتقييد المعتدل ليوتيوب.");
    }

    private static boolean addressReturned(Answer answer) {
        return answer == Answer.ADDRESS || answer == Answer.MIXED ||
                answer == Answer.STRICT || answer == Answer.MODERATE;
    }

    // Parse only the answer chain for the question we actually sent. Never treat
    // a timeout, SERVFAIL, truncated packet, unrelated record or sinkhole as NXDOMAIN.
    static Answer parse(Test test, byte[] wire, int rcode) {
        return parse(test.host, test.type, wire, rcode, false);
    }

    // Keep AdGuard's block-page address out of ordinary address and SafeSearch checks.
    static Answer adGuardAnswer(String host, int type, byte[] wire) {
        if (wire == null || wire.length < 12) return Answer.ERROR;
        return parse(host, type, wire, wire[3] & 15, true);
    }

    private static Answer parse(String host, int expectedType, byte[] wire, int rcode, boolean adGuard) {
        if (wire == null || wire.length < 17 || wire.length > 65535 || (rcode != 0 && rcode != 3)) {
            return Answer.ERROR;
        }
        try {
            Reader reader = new Reader(wire);
            reader.position = 2;
            int flags = reader.word();
            if ((flags & 0xfa0f) != (0x8000 | rcode) || reader.word() != 1) return Answer.ERROR;
            int count = reader.word(), other = reader.word() + reader.word();
            if (count + other > 128 || (rcode == 3 && count != 0)) return Answer.ERROR;
            if (!host.equals(reader.name()) || reader.word() != expectedType || reader.word() != 1) {
                return Answer.ERROR;
            }
            Map<String, String> aliases = new HashMap<>();
            Map<String, Answer> records = new HashMap<>();
            for (int i = 0; i < count; i++) {
                String owner = reader.name();
                int type = reader.word(), dnsClass = reader.word();
                reader.position += 4; // TTL
                int size = reader.word(), end = reader.position + size;
                if (end > wire.length) return Answer.ERROR;
                if (dnsClass == 1 && type == 5) {
                    String target = reader.name();
                    if (reader.position != end || aliases.put(owner, target) != null) return Answer.ERROR;
                } else if (dnsClass == 1 && type == expectedType) {
                    if (size != (type == 1 ? 4 : 16)) return Answer.ERROR;
                    byte[] raw=Arrays.copyOfRange(wire, reader.position, end);
                    Answer address = adGuard && size==4 && raw[0]==94 && (raw[1]&255)==140
                            && raw[2]==14 && raw[3]==35 ? Answer.FAMILY_SINK : mapAddress(raw);
                    if (address == Answer.ERROR) return Answer.ERROR;
                    Answer existing = records.put(owner, address);
                    if (existing != null && existing != address) records.put(owner, Answer.MIXED);
                }
                reader.position = end;
            }
            // Authority/additional records cannot prove blocking. Check their framing
            // so that a missing SOA or partial EDNS record cannot masquerade as a pass.
            for (int i = 0; i < other; i++) {
                reader.name();
                reader.position += 8;
                int size = reader.word();
                reader.position += size;
                if (reader.position > wire.length) return Answer.ERROR;
            }
            if (reader.position != wire.length) return Answer.ERROR;
            if (rcode == 3) return Answer.ABSENT;
            String name = host;
            for (int n = 0; aliases.containsKey(name); n++) {
                if (n >= 12 || records.containsKey(name)) return Answer.ERROR;
                name = aliases.get(name);
            }
            return records.containsKey(name) ? records.get(name) : Answer.EMPTY;
        } catch (IllegalArgumentException | IndexOutOfBoundsException | UnknownHostException malformed) {
            return Answer.ERROR;
        }
    }

    private static Answer mapAddress(byte[] raw) throws UnknownHostException {
        InetAddress ip = InetAddress.getByAddress(raw); // binary only, never another lookup
        if (ip.isAnyLocalAddress() || ip.isLoopbackAddress() || ip.isLinkLocalAddress()
                || ip.isSiteLocalAddress() || ip.isMulticastAddress()
                || (raw.length == 16 && (raw[0] & 0xfe) == 0xfc)) return Answer.ERROR;
        byte[] a = ip.getAddress();
        int last = a[a.length - 1] & 255;
        if (a.length == 4 && (a[0] & 255) == 216 && (a[1] & 255) == 239 && a[2] == 38) {
            if (last == 120) return Answer.STRICT;
            if (last == 119) return Answer.MODERATE;
        } else if (a.length == 16 && a[0] == 0x20 && a[1] == 1 && a[2] == 0x48
                && a[3] == 0x60 && a[4] == 0x48 && a[5] == 2 && a[6] == 0 && a[7] == 0x32) {
            for (int i = 8; i < 15; i++) if (a[i] != 0) return Answer.ADDRESS;
            if (last == 0x78) return Answer.STRICT;
            if (last == 0x77) return Answer.MODERATE;
        }
        return Answer.ADDRESS;
    }

    /** Names in replies are frequently compressed. Bound both jumps and expanded length. */
    private static final class Reader {
        private final byte[] data;
        int position;

        Reader(byte[] data) { this.data = data; }

        int word() {
            return (data[position++] & 255) << 8 | (data[position++] & 255);
        }

        String name() {
            StringBuilder text = new StringBuilder();
            int resume = -1;
            for (int steps = 0; steps < 128; steps++) {
                int size = data[position++] & 255;
                if (size == 0) {
                    if (resume >= 0) position = resume;
                    return text.toString();
                }
                if ((size & 0xc0) == 0xc0) {
                    int offset = ((size & 63) << 8) | (data[position++] & 255);
                    if (offset < 12 || offset >= position - 2) throw new IllegalArgumentException();
                    if (resume < 0) resume = position;
                    position = offset;
                    continue;
                }
                if (size > 63) throw new IllegalArgumentException();
                if (text.length() != 0) text.append('.');
                if (text.length() + size > 253) throw new IllegalArgumentException();
                for (int i = 0; i < size; i++) {
                    int c = data[position++] & 255;
                    if (c <= 32 || c >= 127 || c == '.') throw new IllegalArgumentException();
                    text.append((char)(c >= 'A' && c <= 'Z' ? c + 32 : c));
                }
            }
            throw new IllegalArgumentException();
        }
    }
}
