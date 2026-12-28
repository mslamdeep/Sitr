package app.sitr.local;

import android.content.Context;
import android.net.*;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

/** Shared, in-memory only. A result belongs to one generation of the caller's default network. */
final class RouteChecks {
    interface Listener { void changed(); }

    static final long MAX_AGE = 120_000L;
    private final Context context;
    private final ConnectivityManager cm;
    private final WifiCompatibility wifiCheck;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Set<Listener> listeners = new HashSet<>();
    private long generation;
    private boolean inFlight, waiting, callbacks, watchingVpns, unavailable;
    private NetworkProbe.Result report;
    private long finished;
    private Route last;
    private Route independent;
    private long independentAt;

    // A successful control is relevant for this route only. An inconclusive
    // retry is not evidence that a previously observed path is now blocked.
    void noteIndependentAnswer(Route checked) {
        if (checked == null || checked.network == null || !checked.matches(route())) return;
        independent = checked;
        independentAt = SystemClock.elapsedRealtime();
    }

    boolean independentAnswerOn(Route current) {
        if (independent == null) return false;
        if (independent.matches(current) && SystemClock.elapsedRealtime() - independentAt < MAX_AGE)
            return true;
        independent = null;
        return false;
    }
    private final Runnable scheduled = this::launch;

    static RouteChecks of(Context context) {
        SitrApplication app = (SitrApplication) context.getApplicationContext();
        if (app.checks == null) app.checks = new RouteChecks(app);
        return app.checks;
    }

    private RouteChecks(Context app) {
        context = app;
        cm = app.getSystemService(ConnectivityManager.class);
        wifiCheck = new WifiCompatibility(cm,main,this::signal);
    }

    static final class Route {
        final Network network;
        final boolean vpn, privateDns, wifi, mobile, validated, captive;
        private final int fingerprint;
        private final long revision;
        Route(Network network, NetworkCapabilities caps, LinkProperties lp) {
            this.network = network;
            vpn = caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
            revision = vpn ? DnsVpnService.revision() : 0;
            privateDns = lp != null && lp.isPrivateDnsActive()
                    && Policy.HOST.equalsIgnoreCase(lp.getPrivateDnsServerName());
            wifi = caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
            mobile = caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
            captive = caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL);
            validated = !captive && caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            // No stored network identifiers, DNS answers or history.
            fingerprint = linkFingerprint(lp);
        }
        static int linkFingerprint(LinkProperties lp) {
            return lp == null ? 0 : Objects.hash(lp.getDnsServers(), lp.getPrivateDnsServerName(),
                    lp.isPrivateDnsActive(), lp.getRoutes(), lp.getLinkAddresses(), lp.getHttpProxy());
        }
        boolean sameTransport(Route other) {
            return other != null && Objects.equals(network, other.network) && vpn == other.vpn && revision == other.revision
                    && validated == other.validated && captive == other.captive
                    && wifi == other.wifi && mobile == other.mobile;
        }
        boolean sameLinks(LinkProperties lp) {
            return fingerprint == linkFingerprint(lp);
        }
        String label() {
            if (network == null) return I18n.t("لا توجد شبكة متاحة");
            if (vpn) return I18n.t("اتصال VPN خارجي");
            if (wifi) return I18n.t("واي فاي");
            if (mobile) return I18n.t("بيانات الهاتف");
            return I18n.t("الشبكة الحالية");
        }
        boolean matches(Route other) {
            return sameTransport(other) && privateDns == other.privateDns && fingerprint == other.fingerprint;
        }
    }

    Route route() {
        try {
            Network net = cm.getActiveNetwork();
            if (net != null) return new Route(net,cm.getNetworkCapabilities(net),cm.getLinkProperties(net));
        } catch (RuntimeException ignored) { }
        return new Route(null,null,null);
    }

    private void signal() {
        for (Listener listener : new HashSet<>(listeners)) listener.changed();
    }

    // These callbacks run on main. Forget the result immediately but read the
    // replacement route outside the callback, once Android has delivered its changes.
    private final Runnable changed = this::invalidate;
    private void forgetRoute() {
        if (listeners.isEmpty()) return;
        generation++;
        report = null;
        waiting = true;
        main.removeCallbacks(scheduled);
        main.removeCallbacks(changed);
        main.post(changed);
    }

    private final ConnectivityManager.NetworkCallback defaults = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network n) { forgetRoute(); }
        @Override public void onLost(Network n) { forgetRoute(); }
        @Override public void onBlockedStatusChanged(Network n, boolean blocked) { forgetRoute(); }
        @Override public void onLinkPropertiesChanged(Network n, LinkProperties lp) {
            if (last == null || !n.equals(last.network) || !last.sameLinks(lp)) forgetRoute();
        }
        @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
            if (!new Route(n,caps,null).sameTransport(last)) forgetRoute();
        }
    };
    // A split VPN can exclude Sitr. Changes to it may not change our default network.
    private final ConnectivityManager.NetworkCallback vpns = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network n) { wifiCheck.refresh(); forgetRoute(); }
        @Override public void onLost(Network n) { wifiCheck.refresh(); forgetRoute(); }
    };
    void subscribe(Listener listener) {
        if (!listeners.add(listener)) return;
        if (listeners.size() > 1) { listener.changed(); return; }
        unavailable = false;
        try {
            cm.registerDefaultNetworkCallback(defaults,main);
            callbacks = true;
            cm.registerNetworkCallback(new NetworkRequest.Builder()
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .addTransportType(NetworkCapabilities.TRANSPORT_VPN).build(),vpns,main);
            watchingVpns = true;
        } catch (RuntimeException failure) { unavailable = true; }
        wifiCheck.subscribe();
        invalidate();
    }

    void unsubscribe(Listener listener) {
        if (!listeners.remove(listener) || !listeners.isEmpty()) return;
        wifiCheck.unsubscribe();
        main.removeCallbacks(changed);
        main.removeCallbacks(scheduled);
        generation++;
        report = null;
        last = null;
        waiting = false;
        if (callbacks) try { cm.unregisterNetworkCallback(defaults); } catch (RuntimeException ignored) { }
        if (watchingVpns) try { cm.unregisterNetworkCallback(vpns); } catch (RuntimeException ignored) { }
        callbacks = watchingVpns = false;
    }

    private void invalidate() {
        if (listeners.isEmpty()) return;
        generation++;
        last = route();
        main.removeCallbacks(scheduled);
        report = null;
        waiting = true;
        signal();
        main.postDelayed(scheduled, 1200);
    }

    // Invalidate both the cached result and any probe still in flight across a repair.
    void discardResult() {
        report = null;
        generation++;
        invalidate();
    }

    void now() {
        if (listeners.isEmpty()) return;
        wifiCheck.refresh();
        generation++;
        last = route();
        report = null;
        waiting = true;
        main.removeCallbacks(scheduled);
        signal();
        launch();
    }

    private void launch() {
        if (listeners.isEmpty()) return;
        waiting = true;
        if (inFlight) return;
        final long token = ++generation;
        final Route target = route();
        last = target;
        inFlight = true;
        report = null;
        signal();
        executor.execute(() -> {
            NetworkProbe.Result result = null;
            try {
                if (target.network != null) result = NetworkProbe.run(context,target.network);
            } catch (RuntimeException ignored) { }
            final NetworkProbe.Result answer = result;
            main.post(() -> {
                inFlight = false;
                if (listeners.isEmpty()) return;
                if (token != generation || !target.matches(route())) {
                    invalidate();
                    return;
                }
                report = answer;
                finished = SystemClock.elapsedRealtime();
                waiting = false;
                signal();
                main.postDelayed(scheduled, unavailable ? 30_000L : answer == null ||
                        answer.verdict == NetworkProbe.UNKNOWN ? 60_000L : MAX_AGE);
            });
        });
    }

    boolean automaticLimited() { return unavailable; }
    String wifiNotice(Route route,boolean canActivate) { return wifiCheck.notice(route,canActivate); }
    boolean checking() { return waiting; }
    long age() { return Math.max(0L, SystemClock.elapsedRealtime() - finished); }
    NetworkProbe.Result current(Route current) {
        if (waiting || report == null || age() >= MAX_AGE || current == null || !current.matches(last)) return null;
        if (report.verdict == NetworkProbe.PASS &&
                (current.network == null || !current.validated || unavailable ||
                    (current.vpn ? !DnsVpnService.owns(cm,current.network) : !current.privateDns))) return null;
        return report;
    }
    static String headline(int verdict) {
        if (verdict == NetworkProbe.FAIL) return I18n.t("كشف الفحص خللًا في الحجب");
        if (verdict == NetworkProbe.PASS) return I18n.t("نجح اختبار الحجب");
        return I18n.t("تعذّر تأكيد الحجب");
    }
}
