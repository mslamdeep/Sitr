package app.sitr.local;

import android.app.*;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.*;
import android.os.*;
import java.util.concurrent.*;

/** Optional full-device local filter. Only a PIN-approved, journalled lockdown can start it. */
public final class DnsVpnService extends VpnService {
    private static final int NOTICE = 42;
    private static final String CHANNEL = "sitr.dns";
    private static volatile DnsVpnService current;
    private static volatile long revision;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(5,5,0,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(72));
    private final ExecutorService selector = Executors.newSingleThreadExecutor();
    private volatile boolean closed, running;
    private volatile FamilyTransport last = FamilyTransport.UNAVAILABLE;
    private volatile FilterResolver resolver;
    private FilterResolver candidate;
    private volatile boolean backup;
    private volatile RouteChecks.Route physical;
    private ConnectivityManager cm;
    private Policy policy;
    private PendingIntent configure;
    private long generation;
    private boolean selecting, repeat;
    private int retrySeconds = 1;
    private int unconfirmed;
    private final java.util.Set<Network> blocked = new java.util.HashSet<>();

    static long revision() { return revision; }
    static FamilyTransport transport() {
        DnsVpnService service = current;
        return service == null || !service.running ? FamilyTransport.UNAVAILABLE : service.last;
    }
    static String routeLabel() {
        DnsVpnService service = current;
        RouteChecks.Route path = service == null ? null : service.physical;
        FamilyTransport mode = transport();
        if (path == null || mode == FamilyTransport.UNAVAILABLE) return I18n.t("جارٍ التحقّق من الفلتر");
        return path.label() + (mode == FamilyTransport.DOH ? I18n.t(" • احتياطي 443") : I18n.t(" • مشفّر 853"))
                + (service.backup ? " • AdGuard Family" : "");
    }
    static boolean fullRoutes(LinkProperties links) {
        if (links == null) return false;
        boolean ipv4 = false, ipv6 = false;
        for (RouteInfo route : links.getRoutes()) {
            if (!route.isDefaultRoute()) continue;
            if (route.getDestination().getAddress() instanceof java.net.Inet4Address) ipv4 = true;
            else if (route.getDestination().getAddress() instanceof java.net.Inet6Address) ipv6 = true;
        }
        return ipv4 && ipv6;
    }
    static boolean owns(ConnectivityManager cm, Network path) {
        DnsVpnService service = current;
        if (Build.VERSION.SDK_INT < 30 || service == null || !service.running
                || path == null || service.resolver == null || service.last == FamilyTransport.UNAVAILABLE
                || !NativeTunnel.active()) return false;
        try {
            NetworkCapabilities caps = cm.getNetworkCapabilities(path);
            LinkProperties lp = cm.getLinkProperties(path);
            return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    && caps.getOwnerUid() == android.os.Process.myUid() && fullRoutes(lp)
                    && lp.getDnsServers().size() == 2
                    && lp.getDnsServers().contains(InetAddresses.parseNumericAddress(DnsPacket.DNS4))
                    && lp.getDnsServers().contains(InetAddresses.parseNumericAddress(DnsPacket.DNS6))
                    && service.isAlwaysOn() && service.isLockdownEnabled()
                    && service.policy.compatibilityLockdown() && service == current;
        } catch (RuntimeException unavailable) { return false; }
    }

    static void stopApproved() {
        DnsVpnService live = current;
        if (live != null) live.main.post(() -> {
            if (current == live && !live.policy.compatibilityLockdown()) {
                live.shutdown(); live.stopSelf();
            }
        });
    }

    static String providerStatus() {
        DnsVpnService live=current;
        FilterResolver active=live==null ? null : live.resolver;
        return active==null || !active.multiple() ? I18n.t("بانتظار اتصال الفحص الثلاثي") : active.extraStatus();
    }

    static void reloadProviders() {
        DnsVpnService live=current;
        if(live!=null)live.main.post(()->{
            if(current!=live || live.closed || !live.running) return;
            if(live.resolver==null || live.backup) {
                live.clearRoute();
                live.reconsider();
                return;
            }
            FilterResolver old=live.resolver;
            if(old.multiple()==live.policy.multiple())return;
            if(live.last==FamilyTransport.UNAVAILABLE || live.physical==null || !live.authorized()) {
                live.clearRoute();
                live.reconsider();
                return;
            }
            live.resolver=FilterResolver.onNetwork(live.physical.network,live.last,live::protect,live.policy.multiple());
            live.selector.execute(old::close);
            live.invalidateChecks();
            live.updateNotice();
        });
    }

    private final ConnectivityManager.NetworkCallback changes = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network n) { reconsider(); }
        @Override public void onLost(Network n) { blocked.remove(n); reconsider(); }
        @Override public void onCapabilitiesChanged(Network n,NetworkCapabilities c) { reconsider(); }
        @Override public void onLinkPropertiesChanged(Network n,LinkProperties p) { reconsider(); }
        @Override public void onBlockedStatusChanged(Network n,boolean denied) {
            if (denied) blocked.add(n); else blocked.remove(n);
            reconsider();
        }
    };

    private void invalidateChecks() {
        revision++;
        RouteChecks checks = ((SitrApplication)getApplication()).checks;
        if (checks != null) checks.discardResult();
    }

    private final Runnable select = this::selectRoute;
    private final Runnable recheck = this::reconsider;
    private void reconsider() {
        if (closed || !running) return;
        RouteChecks.Route next;
        try { next = FamilyRoute.find(cm,false,blocked); } catch (RuntimeException e) { next = null; }
        if (next != null && next.matches(physical)
                && ((resolver != null && last != FamilyTransport.UNAVAILABLE) || selecting)) return;
        clearRoute();
        physical = next;
        main.postDelayed(select,300);
    }

    private void clearRoute() {
        main.removeCallbacks(recheck);
        main.removeCallbacks(select);
        generation++;
        if(candidate!=null) {
            candidate.close();
            candidate=null;
        }
        FilterResolver old = resolver;
        resolver = null;
        backup=false;
        physical = null;
        last = FamilyTransport.UNAVAILABLE;
        if (old != null) selector.execute(old::close);
        NativeTunnel.networkChanged();
        invalidateChecks();
        updateNotice();
    }

    private void selectRoute() {
        if (closed || !running) return;
        if (selecting) { repeat = true; return; }
        final RouteChecks.Route route = physical;
        if (route == null) { main.postDelayed(recheck, 10000); return; }
        selecting = true;
        final long token = generation;
        // Only a previously approved triple route may start on the fallback.
        // Ordinary VPN and initial enrollment probes remain CleanBrowsing-only.
        final boolean multiple=policy.multiple();
        final FilterResolver test=FilterResolver.onNetwork(route.network,FamilyTransport.DOT,this::protect,multiple);
        candidate=test;
        selector.execute(() -> {
            FamilyTransport answer = FamilyTransport.UNAVAILABLE;
            try { answer = test.probeTransport(); } catch (RuntimeException ignored) {}
            final FamilyTransport verified = answer;
            main.post(() -> {
                selecting = false;
                if(candidate==test)candidate=null;
                if (closed || !running) { test.close(); repeat = false; return; }
                if (repeat || token != generation || policy.multiple()!=multiple) {
                    test.close();
                    repeat = false;
                    main.removeCallbacks(select);
                    main.post(select);
                    return;
                }
                try {
                    if (!route.matches(FamilyRoute.find(cm,false,blocked))) { test.close(); reconsider(); return; }
                    if (verified != FamilyTransport.UNAVAILABLE && NativeTunnel.active()
                            && isAlwaysOn() && isLockdownEnabled() && policy.compatibilityLockdown()
                            && setUnderlyingNetworks(new Network[]{route.network})) {
                        resolver = test;
                        backup=test.onBackup();
                        last = verified;
                        invalidateChecks();
                        updateNotice();
                        return;
                    }
                } catch (RuntimeException ignored) {}
                test.close();
                main.postDelayed(select,15000);
            });
        });
    }

    // Pin every outbound flow, not just DNS, to the same filtered physical network.
    boolean bindFlow(int fd) {
        RouteChecks.Route route = physical;
        FilterResolver active = resolver;
        if (closed || active == null || route == null || last == FamilyTransport.UNAVAILABLE || !protect(fd)) return false;
        try (ParcelFileDescriptor copy = ParcelFileDescriptor.fromFd(fd)) {
            route.network.bindSocket(copy.getFileDescriptor());
            return !closed && route == physical && active == resolver;
        } catch (Exception unavailable) { return false; }
    }

    private Notification notification() {
        String text = last == FamilyTransport.UNAVAILABLE
                ? I18n.t("ننتظر اتصالًا مؤكّدًا بالفلتر العائلي. قد يتوقف التصفّح مؤقتًا.")
                : routeLabel() + (policy.multiple() ? I18n.t(" • الفحص الثلاثي") : I18n.t(" • فلتر CleanBrowsing العائلي"));
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notice).setContentTitle(I18n.t("سِتر • الحماية المحلية"))
                .setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text))
                .setOngoing(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_SERVICE)
                .setContentIntent(configure).build();
    }
    private void updateNotice() {
        if (!closed) try { getSystemService(NotificationManager.class).notify(NOTICE,notification()); }
        catch (SecurityException ignored) {}
    }
    private boolean authorized() {
        try {
            return Build.VERSION.SDK_INT >= 30 && Enrollment.verifiedOwner(this)
                    && new PinStore(this).readyForSetup() && policy.compatibilityLockdown()
                    && (!running || (isAlwaysOn() && isLockdownEnabled()));
        } catch (RuntimeException unreadable) { return false; }
    }

    private void establishTunnel() throws java.io.IOException {
        if (prepare(this) != null) throw new SecurityException();
        NativeTunnel.load(this);
        try (ParcelFileDescriptor tunnel = new Builder()
                .setSession(I18n.t("سِتر")).setConfigureIntent(configure).setMtu(1500)
                .setBlocking(false)
                .addAddress("192.0.2.1",32).addAddress("2001:db8:5349::1",128)
                .addDnsServer(DnsPacket.DNS4).addDnsServer(DnsPacket.DNS6)
                .addRoute("0.0.0.0",0).addRoute("::",0).establish()) {
            if (tunnel == null || !isAlwaysOn() || !isLockdownEnabled()
                    || !policy.compatibilityLockdown() || !NativeTunnel.start(tunnel.detachFd()))
                throw new java.io.IOException();
        }
    }

    private final Runnable health = this::maintain;

    // Keep lockdown in force across engine failure. Native cancellation leaves a
    // registered Go engine, so release it before handing over a fresh descriptor.
    private void maintain() {
        if (closed || current != this) return;
        main.removeCallbacks(health);
        boolean approved = authorized();
        if (!approved || !NativeTunnel.active()) {
            if (running) {
                running = false;
                clearRoute();
                NativeTunnel.release(this);
            }
            if (!approved) {
                // A failed binder read never authorizes traffic or a restart.
                if (++unconfirmed >= 4) { shutdown(); stopSelf(); return; }
            } else {
                unconfirmed = 0;
                try {
                    establishTunnel();
                    running = true;
                    reconsider();
                } catch (SecurityException | LinkageError revoked) {
                    shutdown(); stopSelf(); return;
                } catch (java.io.IOException | RuntimeException transientError) {
                    NativeTunnel.release(this);
                    running = false;
                }
            }
        }
        if (running) {
            retrySeconds = 1;
            unconfirmed = 0;
            main.postDelayed(health,15000);
        } else {
            main.postDelayed(health,retrySeconds * 1000L);
            retrySeconds = Math.min(30,2 * retrySeconds);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (closed) return START_NOT_STICKY;
        if (current == this) { maintain(); return closed ? START_NOT_STICKY : START_STICKY; }
        policy = new Policy(this);
        if (!authorized()) {
            stopSelf(); return START_NOT_STICKY;
        }
        try {
            configure = PendingIntent.getActivity(this, 0,
                    new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel(CHANNEL,I18n.t("اتصال سِتر"), NotificationManager.IMPORTANCE_LOW));
            if (Build.VERSION.SDK_INT >= 34)
                startForeground(NOTICE,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(NOTICE,notification());
            cm = getSystemService(ConnectivityManager.class);
            current = this;
            cm.registerNetworkCallback(FamilyRoute.request(false),changes,main);
            maintain();
            return closed ? START_NOT_STICKY : START_STICKY;
        } catch (Exception | LinkageError failure) {
            shutdown(); stopSelf(); return START_NOT_STICKY;
        }
    }

    byte[] forwardDns(byte[] packet) {
        final FilterResolver active = resolver;
        if (closed || active == null || packet == null || packet.length < 17) return null;
        try { FilterResolver.validate(packet,false); }
        catch (java.io.IOException malformed) { return null; }
        Future<byte[]> work = null;
        byte[] answer = null;
        try {
            work = workers.submit(() -> active.resolve(packet, SuggestiveHosts.load(getAssets())));
            answer = work.get(5300,TimeUnit.MILLISECONDS);
        } catch (Exception failed) {
            if (work != null) work.cancel(true);
            if (failed instanceof InterruptedException) Thread.currentThread().interrupt();
        }
        if (closed || resolver != active) return null;
        final boolean alternate=active.onBackup();
        final FamilyTransport mode = alternate ? FamilyTransport.DOH : answer == null ? FamilyTransport.UNAVAILABLE :
                active.prefersHttps() ? FamilyTransport.DOH : FamilyTransport.DOT;
        if (mode != last || alternate!=backup) main.post(() -> {
            if (!closed && resolver == active && alternate==active.onBackup() && (mode != last || alternate!=backup)) {
                backup=alternate;
                last = mode;
                main.removeCallbacks(recheck);
                if (mode == FamilyTransport.UNAVAILABLE) main.postDelayed(recheck,1200);
                updateNotice();
                invalidateChecks();
            }
        });
        return answer;
    }

    private void shutdown() {
        if (closed) return;
        closed = true;
        running = false;
        if (current == this) current = null;
        main.removeCallbacksAndMessages(null);
        if (cm != null) try { cm.unregisterNetworkCallback(changes); } catch (RuntimeException ignored) {}
        NativeTunnel.release(this);
        workers.shutdownNow();
        if(candidate!=null)candidate.close();
        if (resolver != null) selector.execute(resolver::close);
        selector.shutdown();
        invalidateChecks();
        stopForeground(STOP_FOREGROUND_REMOVE);
    }

    @Override public void onRevoke() { main.post(() -> { shutdown(); stopSelf(); }); }
    @Override public void onDestroy() { shutdown(); super.onDestroy(); }
}
