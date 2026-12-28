package app.sitr.local;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.UserManager;

/** Only in the separate debug test APK. Exercise real OS policy on a clean SDK emulator. */
public final class DnsOnlyLab extends Instrumentation {
    private boolean handoff, rebuild;
    private int samples;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        if (args == null || !"fresh-sdk".equals(args.getString("lab"))) {
            finish(Activity.RESULT_CANCELED, new Bundle());
            return;
        }
        handoff = "mobile".equals(args.getString("handoff"));
        rebuild = "yes".equals(args.getString("rebuild"));
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        Context app = getTargetContext();
        Policy policy = new Policy(app, network -> {
            NetworkProbe.Result check = NetworkProbe.runProtected(app, network);
            result.putString("sample" + (++samples), check.detail);
            return check.verdict == NetworkProbe.PASS;
        });
        DevicePolicyManager dpm = app.getSystemService(DevicePolicyManager.class);
        ComponentName admin = new ComponentName(app,AdminReceiver.class);
        SharedPreferences journal = app.getSharedPreferences("sitr_owner_policy", Context.MODE_PRIVATE);
        boolean started = false;
        try {
            if ((app.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE)==0 ||
                    !Build.PRODUCT.startsWith("sdk_") || !Build.MODEL.contains("Android SDK") ||
                    !policy.isOwner() || policy.isManaged() || new PinStore(app).exists() ||
                    (rebuild && !journal.getAll().isEmpty()) ||
                    policy.hasInheritedDnsRestriction() || policy.dnsPlan().hasProvider() ||
                    dpm.getAlwaysOnVpnPackage(admin)!=null || dpm.isAlwaysOnVpnLockdownEnabled(admin)) {
                throw new IllegalStateException("Need fresh debug owner on an SDK emulator");
            }
            Policy.DnsPlan plan = policy.dnsPlan();
            result.putString("initial", plan.mode.name());
            started = true;
            policy.enableDnsOnly(plan, false);
            verifyLocks(policy,dpm,admin);
            result.putString("verified", "DNS + app locks, no always-on or lockdown");
            if (rebuild) {
                rebuildAndVerify(policy,dpm,admin);
                result.putString("healthy", "Rechecked unchanged DNS and app protection");

                // Only the restriction just acquired by this test may be removed.
                String key = UserManager.DISALLOW_CONFIG_PRIVATE_DNS;
                check(journal.getBoolean(key,false) && dpm.getUserRestrictions(admin).getBoolean(key),
                        "Missing test-owned DNS restriction");
                dpm.clearUserRestriction(admin,key);
                UserManager users = app.getSystemService(UserManager.class);
                for (int i=0;i<20 && users.hasUserRestriction(key);i++) Thread.sleep(100);
                check(!dpm.getUserRestrictions(admin).getBoolean(key) && !users.hasUserRestriction(key)
                        && !policy.isEnforced() && !policy.isDnsLocked(), "Lock loss not detected");
                rebuildAndVerify(policy,dpm,admin);
                result.putString("recovered", "Missing Android DNS restriction restored");

                // Simulate the saved flags from an update after Android detached the VPN.
                // No VPN package or VPN restriction is installed, even in the lab.
                check(dpm.setGlobalPrivateDnsModeOpportunistic(admin)==
                        DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR && policy.dnsPlan().needsChange()
                        && dpm.getUserRestrictions(admin).getBoolean(key),
                        "Could not simulate a locked automatic-DNS update");
                check(journal.edit().remove("dns_only").putBoolean("maximum",true)
                        .putBoolean("always_on",true).commit(), "Cannot simulate pre-update journal");
                check(policy.isLegacyVpn() && !policy.isLegacyVpnSelected() && !policy.isEnforced(),
                        "Historical VPN flags mistaken for current protection");
                rebuildAndVerify(policy,dpm,admin);
                result.putString("legacy", "Historical VPN journal converted to DNS only");
            }
            if (handoff) {
                ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
                Network wifi = cm.getActiveNetwork();
                check(cm.getNetworkCapabilities(wifi).hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                        "Expected Wi-Fi at start");
                Bundle ready = new Bundle();
                ready.putString("transition", "Ready for cellular");
                sendStatus(1,ready);
                for (int i=0;i<180 && wifi.equals(cm.getActiveNetwork());i++) Thread.sleep(250);
                Network mobile = cm.getActiveNetwork();
                for (int i=0;i<48 && mobile==null;i++) {
                    Thread.sleep(250);
                    mobile=cm.getActiveNetwork();
                }
                check(mobile!=null && !mobile.equals(wifi) &&
                        cm.getNetworkCapabilities(mobile).hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
                        "No cellular handoff");
                NetworkProbe.Result cellular = NetworkProbe.runProtected(app,mobile);
                result.putString("cellular", cellular.detail);
                check(cellular.verdict==NetworkProbe.PASS && policy.isEnforced(), "Cellular verification failed");
            }
            policy.disable();
            check(!policy.isManaged() && !policy.isDnsLocked() && !policy.hasInheritedDnsRestriction()
                    && !policy.dnsPlan().hasProvider() && policy.isOwner(), "Release failed");
            result.putString("restored", policy.dnsPlan().mode.name());
            status = Activity.RESULT_OK;
        } catch (Exception problem) {
            result.putString("failure", problem.toString());
        } finally {
            try {
                if (started && policy.isManaged()) policy.disable();
            } catch (Exception cleanup) {
                result.putString("cleanup", cleanup.toString());
                status = Activity.RESULT_CANCELED;
            }
            finish(status, result);
        }
    }

    private void rebuildAndVerify(Policy policy, DevicePolicyManager dpm, ComponentName admin)
            throws Exception {
        int before = samples;
        policy.rebuildDnsOnly(policy.dnsPlan());
        check(samples>before, "Rebuild did not recheck the network");
        verifyLocks(policy,dpm,admin);
    }

    private static void verifyLocks(Policy policy, DevicePolicyManager dpm, ComponentName admin) {
        check(policy.isOwner() && policy.isEnforced() && policy.isDnsLocked()
                && policy.isDnsOnly() && !policy.isLegacyVpn(), "DNS lock");
        check(policy.isUninstallProtected() && (Build.VERSION.SDK_INT<30 ||
                policy.isAppControlProtected()), "App protection");
        check(dpm.getAlwaysOnVpnPackage(admin)==null && !dpm.isAlwaysOnVpnLockdownEnabled(admin),
                "Unexpected VPN");
    }

    private static void check(boolean ok, String detail) {
        if (!ok) throw new IllegalStateException(detail);
    }
}
