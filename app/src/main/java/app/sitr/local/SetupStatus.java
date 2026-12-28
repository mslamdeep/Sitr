package app.sitr.local;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * Local, short-lived status channel for an authorized Android shell. No credentials,
 * user identifiers, probe text or policy-changing operations cross this interface.
 */
public final class SetupStatus extends ContentProvider {
    private static final Uri URI = Uri.parse("content://app.sitr.local.setup/v2");
    private static final Uri WORDS = Uri.withAppendedPath(URI,"words");
    private static final long WINDOW = 15 * 60_000L;
    private static volatile Session session;
    static boolean assistantActive() {
        Session link=session;
        return link!=null && link.live(SystemClock.elapsedRealtime());
    }

    // The USB or Wi-Fi link can disappear before Windows sends "end".
    // A successful read keeps the link alive, never the underlying 15-minute consent.
    static final class Session {
        private final long expires;
        private long idleDeadline;

        Session(long start) {
            expires=start+WINDOW;
            idleDeadline=start+30_000L;
        }

        synchronized boolean live(long now) {
            return now < expires && now < idleDeadline;
        }

        synchronized boolean observed(long now) {
            if (!live(now)) return false;
            idleDeadline=Math.min(now+30_000L,expires);
            return true;
        }
    }
    // Only a hint for the visible connection guide. Never used to grant consent or ownership.
    private static volatile long assistantSeenUntil;
    private static volatile String assistantHint="";
    static String computerHint() {
        return SystemClock.elapsedRealtime() < assistantSeenUntil ? assistantHint : "";
    }

    @Override public boolean onCreate() { return true; }

    static boolean viaAssistant(Context c) {
        return c.getSharedPreferences("owner_transition",Context.MODE_PRIVATE)
                .getBoolean("assistant_confirmed",false);
    }

    private static void requireShell() {
        // call() must check its own caller even when the manifest restricts access.
        if (Binder.getCallingUid() != Process.SHELL_UID) throw new SecurityException("Android shell only");
    }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        requireShell();
        if ("guide".equals(method) || "guide_wifi".equals(method)
                || "guide_blocked".equals(method) || "guide_blocked_wifi".equals(method)) {
            assistantHint=method;
            assistantSeenUntil=SystemClock.elapsedRealtime()+45_000L;
            return Bundle.EMPTY;
        }
        if ("end".equals(method)) {
            assistantSeenUntil=0;
            session=null;
            return Bundle.EMPTY;
        }
        if (!"assigned".equals(method) && !"follow".equals(method))
            throw new IllegalArgumentException("Unknown method");
        long identity=Binder.clearCallingIdentity();
        try {
            Context c=getContext();
            if (c==null || !Enrollment.verifiedOwner(c)) return Bundle.EMPTY;
            if ("assigned".equals(method)) {
                // A receipt only. Never used to grant privileges or authorize any action.
                c.getSharedPreferences("owner_transition",Context.MODE_PRIVATE).edit()
                        .putBoolean("assistant_confirmed",true).apply();
            }
            session=new Session(SystemClock.elapsedRealtime());
            return Bundle.EMPTY;
        } finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort) {
        requireShell();
        boolean words=WORDS.equals(uri);
        if ((!URI.equals(uri) && !words) || projection!=null || selection!=null || args!=null || sort!=null)
            throw new IllegalArgumentException("Unsupported query");
        MatrixCursor row=new MatrixCursor(new String[]{words?"words":"progress"});
        String value="unavailable";
        Context context=getContext();
        Session original=session;
        if(words) {
            // Consent, identity and expiry checks also apply to this fixed vocabulary.
            // No URLs, terms, browser names or configuration values are returned.
            if(context!=null && original!=null && original.live(SystemClock.elapsedRealtime())
                    && Looper.myLooper()!=Looper.getMainLooper()) {
                long token=Binder.clearCallingIdentity();
                try {
                    if(Enrollment.verifiedOwner(context)) {
                        String state=SearchPolicy.summary(context);
                        if(original==session && original.live(SystemClock.elapsedRealtime()))value=state;
                    }
                } finally { Binder.restoreCallingIdentity(token); }
            }
        } else if(context!=null && original!=null && original.live(SystemClock.elapsedRealtime())) {
            // RouteChecks keeps one main-thread snapshot per current network generation.
            FutureTask<String> task=new FutureTask<>(()->snapshot(context));
            if(Looper.myLooper()==Looper.getMainLooper()) task.run();
            else new Handler(Looper.getMainLooper()).post(task);
            try {
                String answer=task.get(1800,TimeUnit.MILLISECONDS);
                // Never let a late answer leak into a closed or newly approved session.
                if (original.observed(SystemClock.elapsedRealtime()) && original==session)
                    value=answer;
            } catch(InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch(java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException unavailable) {
                task.cancel(false);
            }
        }
        row.addRow(new String[]{value});
        return row;
    }

    private static String snapshot(Context c) {
        Reading reading=new Reading(c,new Policy(c),new PinStore(c),RouteChecks.of(c));
        if (reading.current && reading.trusted && MainActivity.promptOpen())
            return "v2_"+reading.pin+"_busy_down_testing";
        return reading.progress();
    }

    // A fresh main-thread reading for both screens. A stored policy or a previous network's
    // pass is not evidence that this phone is currently protected.
    static final class Reading {
        final RouteChecks.Route route;
        final NetworkProbe.Result report;
        final boolean owner, trusted, managed, dnsOnly, inherited, legacy, dns, self, enforced;
        final boolean compatible, localTunnel;
        final boolean busy, checking, limited, live, bypass, current, oldVpn, afterUpdate, repair;
        final String pin, policy, probe;

        Reading(Context c,Policy p,PinStore credentials,RouteChecks checks) {
            owner=p.isOwner();
            trusted=owner && Enrollment.verifiedOwner(c);
            busy=MainActivity.operationInProgress();
            managed=p.isManaged();
            dnsOnly=p.isDnsOnly();
            compatible=p.isCompatibility();
            inherited=p.hasInheritedDnsRestriction();
            legacy=p.isLegacyVpn();
            oldVpn=managed && owner && p.isLegacyVpnSelected();
            afterUpdate=managed && ((SitrApplication)c.getApplicationContext()).reviewPending();
            dns=compatible ? p.compatibilityLockdown() : p.isDnsLocked();
            self=owner && p.isUninstallProtected() &&
                    (Build.VERSION.SDK_INT<30 || p.isAppControlProtected());
            enforced=(dnsOnly || compatible) && !legacy && !oldVpn && p.isEnforced() && dns && self;
            pin=pinState(credentials);
            route=checks.route();
            checking=checks.checking();
            limited=checks.automaticLimited();
            localTunnel=compatible && route.vpn && DnsVpnService.owns(
                    c.getSystemService(android.net.ConnectivityManager.class),route.network);
            live=route.network!=null && route.validated && !route.captive &&
                    (compatible ? localTunnel && DnsVpnService.transport()!=FamilyTransport.UNAVAILABLE
                            : !route.vpn && route.privateDns);
            NetworkProbe.Result candidate=checks.current(route);
            current=route.matches(checks.route()) && owner==p.isOwner();
            report=current?candidate:null;
            bypass=current && checks.independentAnswerOn(route);
            probe=probeState(live,trusted && current && enforced,busy,checking,
                    bypass,limited || !"ready".equals(pin),report==null?NetworkProbe.UNKNOWN:report.verdict);
            // An old journal alone does not prove Android still enforces always-on.
            // A network outage must not be described as loss of the DNS restriction.
            repair=managed && !legacy && !oldVpn && (!enforced || "legacy".equals(pin)
                    || (afterUpdate && !checking && live && !bypass && report!=null
                        && report.verdict==NetworkProbe.FAIL));
            policy=busy?"busy":oldVpn?"oldvpn":legacy?"legacy":inherited?"inherited":
                    repair?"repair":enforced?"locked":managed?"partial":"off";
        }

        boolean protectedNow() { return "locked".equals(policy) && "pass".equals(probe); }

        String progress() {
            if (!trusted) return "not_owner";
            if (!current) return "unavailable";
            return "v2_"+pin+"_"+policy+"_"+(route.vpn && !localTunnel?"vpn":live?"dns":"down")+"_"+probe;
        }
    }

    static String pinState(PinStore pin) {
        try {
            return !pin.exists()?"none":pin.needsUpgrade()?"legacy":pin.readyForSetup()?"ready":"unknown";
        } catch (ClassCastException malformed) { return "unknown"; }
    }

    static String probeState(boolean live,boolean locked,boolean busy,boolean checking,
                             boolean bypass,boolean limited,int result) {
        if (busy && !bypass) return "testing";
        return verdict(live,locked,checking,bypass,limited,result);
    }

    static String verdict(boolean live,boolean enforced,boolean checking,boolean bypass,
                          boolean limited,int result) {
        if (bypass) return "bypass";
        if (!live || !enforced) return "unknown";
        if (checking) return "testing";
        if (result==NetworkProbe.FAIL) return "fail";
        return result==NetworkProbe.PASS && !limited ? "pass" : "unknown";
    }

    @Override public String getType(Uri uri) { return null; }
    @Override public int delete(Uri u,String s,String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u,ContentValues v,String s,String[] args) { throw new UnsupportedOperationException(); }
    @Override public Uri insert(Uri u,ContentValues v) { throw new UnsupportedOperationException(); }
}
