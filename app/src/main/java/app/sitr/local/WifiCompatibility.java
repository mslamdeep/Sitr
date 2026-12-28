package app.sitr.local;

import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.SystemClock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** An independent Wi-Fi diagnosis. Never substitutes for the device's live filter test. */
final class WifiCompatibility extends ConnectivityManager.NetworkCallback {
    private final ConnectivityManager cm;
    private final Handler main;
    private final Runnable update;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable check = this::start;
    private boolean subscribed, running, pending;
    private long epoch, expires;
    private RouteChecks.Route sample;
    private FamilyTransport result;
    private Network reported;
    private final java.util.Set<Network> blocked = new java.util.HashSet<>();
    private long nextReport;

    WifiCompatibility(ConnectivityManager cm, Handler main, Runnable update) {
        this.cm = cm;
        this.main = main;
        this.update = update;
    }

    void subscribe() {
        if (subscribed) return;
        try {
            cm.registerNetworkCallback(FamilyRoute.request(true), this, main);
            subscribed = true;
            refresh();
        } catch (RuntimeException unavailable) {
            // The ordinary protection check remains independent.
        }
    }

    void unsubscribe() {
        if (subscribed) try { cm.unregisterNetworkCallback(this); } catch (RuntimeException ignored) {}
        subscribed = pending = false;
        blocked.clear();
        sample = null;
        result = null;
        epoch++;
        main.removeCallbacks(check);
    }

    @Override public void onAvailable(Network n) { refresh(); }
    @Override public void onLost(Network n) { blocked.remove(n); if (n.equals(reported)) reported = null; refresh(); }
    @Override public void onLinkPropertiesChanged(Network n, LinkProperties lp) {
        if (sample == null || !n.equals(sample.network) || !sample.sameLinks(lp)) refresh();
    }
    @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities c) {
        if (!new RouteChecks.Route(n,c,null).sameTransport(sample) || !FamilyRoute.usable(c)) refresh();
    }
    @Override public void onBlockedStatusChanged(Network n,boolean denied) {
        if (denied) blocked.add(n); else blocked.remove(n);
        refresh();
    }

    void refresh() {
        if (!subscribed) return;
        epoch++;
        sample = null;
        result = null;
        main.removeCallbacks(check);
        main.postDelayed(check, 1800);
    }

    private void start() {
        if (!subscribed) return;
        if (running) { pending = true; return; }
        try {
            if (FamilyRoute.hasVpn(cm)) return;
            sample = FamilyRoute.find(cm,true,blocked);
            if (sample == null || (sample.validated && sample.privateDns)) return;
        } catch (RuntimeException ignored) { return; }
        final long token = epoch;
        final RouteChecks.Route wifi = sample;
        running = true;
        worker.execute(() -> {
            FamilyTransport answer = FamilyTransport.UNAVAILABLE;
            try { answer = FamilyTransport.probe(wifi.network); } catch (RuntimeException ignored) {}
            final FamilyTransport observed = answer;
            main.post(() -> {
                running = false;
                if (!subscribed) return;
                if (pending) { pending = false; refresh(); return; }
                if (token != epoch) return;
                try {
                    if (!wifi.matches(FamilyRoute.snapshot(cm,wifi.network)) || FamilyRoute.hasVpn(cm)) return;
                    result = observed;
                    long now = SystemClock.elapsedRealtime();
                    expires = now + 90000;
                    main.postDelayed(check,60000);
                    // Android alone selects the replacement default. No binding of the process.
                    if (observed == FamilyTransport.DOH && wifi.privateDns && !wifi.validated
                            && wifi.network.equals(cm.getActiveNetwork())
                            && (!wifi.network.equals(reported) || now >= nextReport)) {
                        reported = wifi.network;
                        nextReport = now + 300000;
                        cm.reportNetworkConnectivity(wifi.network,false);
                    }
                } catch (RuntimeException ignored) { }
                update.run();
            });
        });
    }

    String notice(RouteChecks.Route active, boolean canActivate) {
        if (!subscribed || result == null || sample == null || active.vpn
                || SystemClock.elapsedRealtime() >= expires) return "";
        try {
            if (!sample.matches(FamilyRoute.snapshot(cm,sample.network)) || FamilyRoute.hasVpn(cm)) return "";
        } catch (RuntimeException stale) { return ""; }
        return describe(result, sample.validated, active.mobile, canActivate);
    }

    static String describe(FamilyTransport transport, boolean validated, boolean cellular, boolean canActivate) {
        String mobile = cellular ? I18n.t(" الاتصال الحالي عبر بيانات الهاتف وقد تُحتسب رسوم.") : "";
        if (transport == FamilyTransport.DOH)
            return I18n.t("تعذّر اتصال واي فاي بفلتر سِتر عبر 853. نجح اختباره المشفّر عبر 443.")
                    + (canActivate ? I18n.t(" لتستخدمه التطبيقات فعّل «الاتصال الاحتياطي».")
                            : I18n.t(" اطلب من مسؤول الشبكة السماح للفلتر العائلي عبر TCP 853.")) + mobile;
        if (transport == FamilyTransport.UNAVAILABLE)
            return I18n.t("لم نتأكّد من الفلتر العائلي على واي فاي عبر 853 أو 443. جرّب شبكة موثوقة ثم أعد الفحص.") + mobile;
        return validated ? "" : I18n.t("استجاب خادم الحجب عبر 853. لم يؤكّد أندرويد اتصال واي فاي بالإنترنت بعد.") + mobile;
    }
}
