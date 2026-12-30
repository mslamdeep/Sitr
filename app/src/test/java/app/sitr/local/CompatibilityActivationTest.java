package app.sitr.local;

import android.app.Application;
import android.app.NotificationManager;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.*;
import android.os.UserManager;
import java.util.Set;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.*;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowNetworkCapabilities;
import org.robolectric.shadows.ShadowNetworkInfo;
import static android.app.admin.DevicePolicyManager.*;
import static android.net.NetworkCapabilities.*;
import static android.os.UserManager.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Exercise the real approval journal and Android writes with only the network edges simulated. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={30,36},shadows={CompatibilityActivationTest.Admin.class,EnrollmentTest.Trust.class,
        CompatibilityActivationTest.Upstream.class,CompatibilityActivationTest.Tunnel.class},
        instrumentedPackages={"app.sitr.local.EnrollmentIdentity","app.sitr.local.FamilyTransport",
                "app.sitr.local.DnsVpnService"})
public class CompatibilityActivationTest {
    private Application app;
    private Admin admin;
    private Policy policy;
    private SharedPreferences journal;
    private boolean pass;
    private static boolean working, ready;

    @Implements(className="app.sitr.local.FamilyTransport",isInAndroidSdk=false)
    public static class Upstream {
        @Implementation protected static FamilyTransport probe(Network n) {
            return n!=null && working ? FamilyTransport.DOH : FamilyTransport.UNAVAILABLE;
        }
    }
    @Implements(className="app.sitr.local.DnsVpnService",isInAndroidSdk=false)
    public static class Tunnel {
        @Implementation protected static boolean owns(ConnectivityManager cm,Network network) {
            return ready && network!=null && network.equals(cm.getActiveNetwork());
        }
        @Implementation protected static FamilyTransport transport() {
            return ready ? FamilyTransport.DOH : FamilyTransport.UNAVAILABLE;
        }
        @Implementation protected static void stopApproved() { ready=false; }
        @Implementation protected static void reloadProviders() { }
    }
    @Implements(DevicePolicyManager.class)
    public static class Admin extends OwnerPolicyTest.FakeDpm {
        boolean denyLock, interrupted;
        final java.util.Map<String,Bundle> policies=new java.util.HashMap<>();
        int browserWrites;
        @Implementation protected Bundle getApplicationRestrictions(ComponentName admin,String pkg) {
            return new Bundle(policies.getOrDefault(pkg,new Bundle()));
        }
        @Implementation protected void setApplicationRestrictions(ComponentName admin,String pkg,Bundle data) {
            assertTrue(lockdown && ready);
            browserWrites++;
            policies.put(pkg,new Bundle(data));
        }
        @Implementation protected void addUserRestriction(ComponentName admin,String key) {
            if (DISALLOW_CONFIG_VPN.equals(key)) setRestriction(key,true);
            else super.addUserRestriction(admin,key);
        }
        @Implementation protected Set<String> getAlwaysOnVpnLockdownWhitelist(ComponentName name) {
            return lockdown ? Set.of() : null;
        }
        @Implementation protected void setAlwaysOnVpnPackage(ComponentName name,String pkg,boolean lock,Set<String> allowed) {
            assertNull(vpn);
            assertTrue(lock);
            assertTrue(allowed.isEmpty());
            assertEquals(name.getPackageName(),pkg);
            assertTrue(users.hasUserRestriction(DISALLOW_CONFIG_PRIVATE_DNS));
            assertTrue(users.hasUserRestriction(DISALLOW_CONFIG_VPN));
            assertTrue(uninstall);
            assertTrue(disabled.contains(pkg));
            vpnWrites++;
            vpn=pkg;
            lockdown=!denyLock;
            ready=lockdown;
        }
        @Implementation protected int setGlobalPrivateDnsModeOpportunistic(ComponentName name) {
            assertTrue(lockdown && ready);
            assertEquals(name.getPackageName(),vpn);
            int answer=super.setGlobalPrivateDnsModeOpportunistic(name);
            if(interrupted) throw new IllegalStateException("interrupted after write");
            return answer;
        }
    }

    @Before public void setup() throws Exception {
        app=RuntimeEnvironment.getApplication();
        EnrollmentTest.Trust.self=true;
        admin=Shadow.extract(app.getSystemService(DevicePolicyManager.class));
        admin.users=app.getSystemService(UserManager.class);
        admin.vpn=null;admin.lockdown=false;
        admin.setRestriction(DISALLOW_CONFIG_PRIVATE_DNS,false);
        admin.setRestriction(DISALLOW_CONFIG_VPN,false);
        journal=app.getSharedPreferences("sitr_owner_policy",Context.MODE_PRIVATE);
        assertTrue(journal.edit().clear().commit());
        new PinStore(app).create("8K3V7J2D9R5A".toCharArray());
        ConnectivityManager cm=app.getSystemService(ConnectivityManager.class);
        shadowOf(cm).clearAllNetworks();
        shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_WIFI,0,true,NetworkInfo.State.CONNECTED));
        NetworkCapabilities caps=ShadowNetworkCapabilities.newInstance();
        ShadowNetworkCapabilities c=Shadow.extract(caps);
        c.addTransportType(TRANSPORT_WIFI);
        c.addCapability(NET_CAPABILITY_INTERNET);
        c.addCapability(NET_CAPABILITY_NOT_VPN);
        c.addCapability(NET_CAPABILITY_NOT_SUSPENDED);
        shadowOf(cm).setNetworkCapabilities(cm.getActiveNetwork(),caps);
        shadowOf(cm).setLinkProperties(cm.getActiveNetwork(),new LinkProperties());
        working=pass=true;ready=false;
        policy=new Policy(app, n -> pass);
    }

    @After public void reset() { EnrollmentTest.Trust.self=false; ready=working=false; }

    private void strict() {
        admin.setRestriction(DISALLOW_CONFIG_PRIVATE_DNS,true);
        admin.disabled.add(app.getPackageName());
        admin.uninstall=true;
        admin.host=Policy.HOST;admin.mode=PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
        assertTrue(journal.edit().putBoolean("managed",true).putBoolean("dns_only",true)
                .putBoolean(DISALLOW_CONFIG_PRIVATE_DNS,true).putBoolean("app_control",true)
                .putBoolean("uninstall",true).putBoolean("restore_auto",true).commit());
        assertTrue(policy.isEnforced());
    }

    private void enable() throws Exception {
        Policy.DnsPlan plan=policy.dnsPlan();
        boolean managed=policy.isManaged(),retry=policy.isCompatibility();
        FutureTask<Void> run=new FutureTask<>(()->{policy.enableCompatibility(plan,managed,retry);return null;});
        new Thread(run,"compatibility-activation-test").start();
        try { run.get(8,TimeUnit.SECONDS); }
        catch(ExecutionException failed) {
            if (failed.getCause() instanceof Exception e) throw e;
            throw failed;
        }
    }

    private void changeProviders(boolean active) throws Exception {
        FutureTask<Void> run=new FutureTask<>(()->{policy.setMultiple(active);return null;});
        new Thread(run,"provider-change-test").start();
        try { run.get(8,TimeUnit.SECONDS); }
        catch(ExecutionException failure) { throw (Exception)failure.getCause(); }
    }

    private void install(SearchPolicy.Browser browser) {
        PackageInfo info=new PackageInfo();
        info.packageName=browser.pkg;
        info.applicationInfo=new ApplicationInfo();
        info.applicationInfo.packageName=browser.pkg;
        info.applicationInfo.enabled=true;
        shadowOf(app.getPackageManager()).installPackage(info);
    }

    private String together(FullProtection plan) throws Exception {
        FutureTask<String> task=new FutureTask<>(()->plan.apply(app,policy));
        new Thread(task,"together-test").start();
        try {return task.get(10,TimeUnit.SECONDS);}
        catch(ExecutionException failure){throw (Exception)failure.getCause();}
    }

    @Test public void refreshOnlyReviewedWordRulesAndRejectChangedBrowserBeforeWriting() throws Exception {
        enable();
        for(var browser:SearchPolicy.Browser.values()) install(browser);
        var chrome=SearchPolicy.Browser.CHROME;
        var brave=SearchPolicy.Browser.BRAVE;
        FutureTask<Void> run=new FutureTask<>(()->{
            policy.setSearchFilter(true,chrome);
            policy.setSearchFilter(true,brave);
            admin.policies.get(chrome.pkg).remove("URLBlocklist");
            app.getSharedPreferences("sitr_search_policy_"+brave.pkg,Context.MODE_PRIVATE)
                    .edit().putInt("rules_format",0).commit();
            var expected=SearchPolicy.recordedStates(app);
            assertEquals(SearchPolicy.Status.MISSING,expected.get(chrome));
            assertEquals(SearchPolicy.Status.UPDATE,expected.get(brave));
            Bundle before=new Bundle(admin.policies.get(brave.pkg));
            admin.policies.get(brave.pkg).putString("URLBlocklist","other policy");
            assertThrows(IllegalStateException.class,()->policy.updateSearchFilters(expected));
            assertEquals(2,admin.browserWrites);
            admin.policies.put(brave.pkg,before);
            policy.updateSearchFilters(expected);
            assertEquals(SearchPolicy.Status.CURRENT,SearchPolicy.inspect(app,chrome));
            assertEquals(SearchPolicy.Status.CURRENT,SearchPolicy.inspect(app,brave));
            assertFalse(SearchPolicy.recorded(app,SearchPolicy.Browser.EDGE));
            assertThrows(IllegalStateException.class,()->policy.updateSearchFilters(expected));
            return null;
        });
        new Thread(run,"browser-refresh-test").start();
        run.get(10,TimeUnit.SECONDS);
        assertEquals(4,admin.browserWrites);
        assertEquals(1,admin.vpnWrites);
        assertTrue(policy.isEnforced());
        assertFalse(policy.multiple());
    }

    @Test public void togetherAppliesAllReviewedBrowsersOnlyAfterLockAndDoesNotRewriteThem() throws Exception {
        shadowOf(app.getSystemService(NotificationManager.class)).setNotificationsEnabled(true);
        for(var browser:SearchPolicy.Browser.values()) install(browser);
        var plan=new FullProtection(app,policy);
        assertTrue(plan.triple);
        assertEquals("Chrome / Brave / Edge",plan.names());
        assertFalse(policy.isManaged() || WatchService.requested(app));
        assertEquals("",together(plan));
        assertTrue(policy.isEnforced() && policy.multiple() && WatchService.requested(app));
        assertEquals(3,admin.browserWrites);
        for(var browser:SearchPolicy.Browser.values()) {
            assertTrue(SearchPolicy.enabled(app,browser));
            assertTrue(admin.policies.get(browser.pkg).getBoolean("ForceGoogleSafeSearch"));
        }
        assertEquals("",together(new FullProtection(app,policy)));
        assertEquals(3,admin.browserWrites);
        assertEquals(1,admin.vpnWrites);
    }

    @Test public void togetherReportsForeignRulesAndDeniedNotificationsAndSkipsNewBrowser() throws Exception {
        strict();
        shadowOf(app.getSystemService(NotificationManager.class)).setNotificationsEnabled(false);
        install(SearchPolicy.Browser.CHROME);
        install(SearchPolicy.Browser.BRAVE);
        Bundle external=new Bundle();
        external.putString("URLBlocklist","other");
        admin.policies.put(SearchPolicy.Browser.CHROME.pkg,external);
        var plan=new FullProtection(app,policy);
        install(SearchPolicy.Browser.EDGE);
        String result=together(plan);
        assertTrue(result.contains("Chrome") && result.contains(I18n.t("لم تبدأ المراقبة. راجع إذن الإشعارات.")));
        assertTrue(policy.isEnforced() && policy.multiple() && SearchPolicy.enabled(app,SearchPolicy.Browser.BRAVE));
        assertEquals(1,admin.browserWrites);
        assertEquals("other",admin.policies.get(SearchPolicy.Browser.CHROME.pkg).getString("URLBlocklist"));
        assertFalse(SearchPolicy.enabled(app,SearchPolicy.Browser.EDGE) || WatchService.requested(app));
    }

    @Test public void togetherRejectsChangedSettingsAndDoesNotStartExtrasAfterFailedValidation() {
        install(SearchPolicy.Browser.CHROME);
        var plan=new FullProtection(app,policy);
        strict();
        assertThrows(IllegalStateException.class,()->together(plan));
        working=false;
        assertThrows(IllegalStateException.class,()->together(new FullProtection(app,policy)));
        assertEquals(0,admin.vpnWrites+admin.dnsWrites+admin.browserWrites);
        assertTrue(policy.isEnforced() && policy.isDnsOnly());
        assertFalse(policy.multiple() || WatchService.requested(app));
    }

    @Test public void extraProvidersRequireTheirOwnApprovalAndExistingLocalLock() throws Exception {
        strict();
        assertFalse(policy.multiple());
        assertThrows(IllegalStateException.class,()->changeProviders(true));
        enable();
        assertFalse(policy.multiple());
        changeProviders(true);
        assertTrue(new Policy(app).multiple());
        enable();
        assertTrue(policy.multiple());
        changeProviders(false);
        assertFalse(policy.multiple());
        assertTrue(policy.isEnforced() && policy.compatibilityLockdown());
        assertEquals(1,admin.vpnWrites);
    }

    @Test public void newOwnerCanUseVerifiedFamilyHttpsOnFirstNetwork() throws Exception {
        enable();
        assertTrue(policy.isEnforced() && policy.compatibilityLockdown());
        assertEquals(0,admin.dnsWrites);
        assertEquals(1,admin.vpnWrites);
    }
    @Test public void existingStrictPolicyChangesOnlyInsideConfirmedLockdown() throws Exception {
        strict();
        enable();
        assertTrue(policy.isCompatibility() && policy.isEnforced());
        assertEquals(1,admin.dnsWrites);
        assertTrue(journal.getBoolean("restore_auto",false));
        assertFalse(journal.contains("previous_dns_host"));
    }
    @Test public void failedLockdownPreservesStrictModeAndDoesNotTakeOverAnotherVpn() {
        strict();admin.denyLock=true;
        assertThrows(IllegalStateException.class,this::enable);
        assertEquals(0,admin.dnsWrites);
        assertEquals(Policy.HOST,admin.host);
        assertTrue(policy.isEnforced() && policy.isDnsOnly());
        assertNull(admin.vpn);
        admin.vpn="another.provider";
        int writes=admin.vpnWrites;
        assertThrows(IllegalStateException.class,this::enable);
        assertEquals(writes,admin.vpnWrites);
        assertEquals("another.provider",admin.vpn);
    }
    @Test public void unreachableProviderDoesNotChangeAnyPolicy() {
        strict(); working=false;
        assertThrows(IllegalStateException.class,this::enable);
        assertTrue(policy.isEnforced() && policy.isDnsOnly());
        assertEquals(0,admin.vpnWrites+admin.dnsWrites);
    }
    @Test public void interruptedWriteKeepsLockdownAndCanBeRetriedWithoutExtraWrites() throws Exception {
        strict();admin.interrupted=true;
        assertThrows(IllegalStateException.class,this::enable);
        assertTrue(policy.compatibilityLockdown());
        assertFalse(policy.isEnforced());
        admin.interrupted=false;
        enable();
        assertTrue(policy.isEnforced());
        assertEquals(1,admin.vpnWrites);
        assertEquals(1,admin.dnsWrites);
    }
    @Test public void failedRouteProbeCannotClaimProtectionOrRemoveLockdown() throws Exception {
        strict();pass=false;
        assertThrows(IllegalStateException.class,this::enable);
        assertFalse(policy.isEnforced());
        assertTrue(policy.compatibilityLockdown());
        pass=true;enable();
        assertTrue(policy.isEnforced());
    }
}
