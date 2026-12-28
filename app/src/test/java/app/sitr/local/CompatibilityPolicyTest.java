package app.sitr.local;

import android.app.Application;
import android.app.NotificationManager;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Process;
import android.os.UserManager;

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
import org.robolectric.shadows.ShadowApplication;

import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static android.app.admin.DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC;
import static android.app.admin.DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
import static android.os.UserManager.DISALLOW_CONFIG_PRIVATE_DNS;
import static android.os.UserManager.DISALLOW_CONFIG_VPN;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Simulate a restart after a completed compatibility activation. No tunnel or sockets are opened. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {30, 36}, shadows = {CompatibilityPolicyTest.LockdownDpm.class,
        EnrollmentTest.Trust.class}, instrumentedPackages = {"app.sitr.local.EnrollmentIdentity"})
public class CompatibilityPolicyTest {
    private static final String COMPAT = "family_compatibility_v1";
    private Application app;
    private SharedPreferences journal;
    private LockdownDpm system;
    private Policy policy;

    @Implements(DevicePolicyManager.class)
    public static class LockdownDpm extends OwnerPolicyTest.FakeDpm {
        Set<String> exceptions = Set.of();
        boolean denyRead;

        @Implementation protected Set<String> getAlwaysOnVpnLockdownWhitelist(ComponentName admin) {
            if (denyRead) throw new SecurityException("Lockdown exemptions unavailable");
            return exceptions;
        }
    }

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        EnrollmentTest.Trust.self = true;
        system = Shadow.extract(app.getSystemService(DevicePolicyManager.class));
        system.users = app.getSystemService(UserManager.class);
        system.setRestriction(DISALLOW_CONFIG_PRIVATE_DNS, true);
        system.setRestriction(DISALLOW_CONFIG_VPN, true);
        system.vpn = app.getPackageName();
        system.lockdown = true;
        system.uninstall = true;
        system.disabled.add(app.getPackageName());
        journal = app.getSharedPreferences("sitr_owner_policy", Context.MODE_PRIVATE);
        assertTrue(journal.edit().clear().putBoolean("managed", true)
                .putBoolean(COMPAT, true).putBoolean("dns_only", true)
                .putBoolean("family_filter", true).putBoolean("always_on", true)
                .putBoolean(DISALLOW_CONFIG_PRIVATE_DNS, true).putBoolean(DISALLOW_CONFIG_VPN, true)
                .putBoolean("app_control", true).putBoolean("uninstall", true).commit());
        policy = new Policy(app);
    }

    @After public void clearTrust() { EnrollmentTest.Trust.self = false; }

    private static void worker(OwnerPolicyTest.Operation action) throws Exception {
        FutureTask<Void> work = new FutureTask<>(() -> { action.run(); return null; });
        new Thread(work, "compatibility-policy-test").start();
        try {
            work.get(10, TimeUnit.SECONDS);
        } catch (ExecutionException error) {
            if (error.getCause() instanceof Exception cause) throw cause;
            throw error;
        }
    }

    private void assertNotLocked() {
        assertFalse(policy.compatibilityLockdown());
        assertFalse(policy.isEnforced());
    }

    @Test public void compatiblePolicyIsDistinctFromDnsOnlyAndRetiredTunnel() {
        assertTrue(policy.isCompatibility());
        assertTrue(policy.hasFilter());
        assertFalse(policy.isDnsOnly());
        assertFalse(policy.isLegacyVpn());
        assertFalse(policy.isLegacyVpnSelected());
        assertTrue(policy.compatibilityLockdown());
        assertTrue(policy.isEnforced());
        assertTrue(journal.edit().remove(COMPAT).commit());
        assertFalse(policy.isCompatibility());
        assertTrue(policy.isLegacyVpn());
        assertNotLocked();
        assertTrue(journal.edit().putBoolean(COMPAT, true).remove("managed").commit());
        assertFalse(policy.isCompatibility());
        assertFalse(policy.hasFilter());
        assertNotLocked();
    }

    @Test public void lockdownCanProtectTransitionWithoutReportingSetupComplete() {
        assertTrue(journal.edit().putBoolean("in_progress", true).commit());
        assertTrue(policy.compatibilityLockdown());
        assertFalse(policy.isEnforced());
        assertTrue(journal.edit().remove("in_progress").commit());
        system.mode = PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
        system.host = Policy.HOST;
        assertTrue(policy.compatibilityLockdown());
        assertFalse(policy.isEnforced());
        system.mode = PRIVATE_DNS_MODE_OPPORTUNISTIC;
        system.rejectRead = true;
        assertFalse(policy.isEnforced());
    }

    @Test public void onlyConfirmedEmptyExceptionSetPermitsLockdown() {
        assertTrue(policy.compatibilityLockdown());
        system.exceptions = Set.of("other.package");
        assertNotLocked();
        // Android can return null when the VPN was detached between the two reads.
        system.exceptions = null;
        assertNotLocked();
        system.exceptions = Set.of();
        system.denyRead = true;
        assertNotLocked();
        system.denyRead = false;
        assertTrue(policy.isEnforced());
    }

    @Test public void liveRestrictionsAndOwnedJournalAreBothRequired() {
        for (String key : new String[]{DISALLOW_CONFIG_PRIVATE_DNS, DISALLOW_CONFIG_VPN}) {
            system.restrictions.putBoolean(key, false);
            assertNotLocked();
            system.setRestriction(key, true);
            shadowOf(system.users).setUserRestriction(Process.myUserHandle(), key, false);
            assertNotLocked();
            system.setRestriction(key, true);
        }
        for (String key : new String[]{DISALLOW_CONFIG_PRIVATE_DNS, DISALLOW_CONFIG_VPN, "always_on"}) {
            assertTrue(journal.edit().remove(key).commit());
            assertNotLocked();
            assertTrue(journal.edit().putBoolean(key, true).commit());
        }
        assertTrue(policy.isEnforced());
    }

    @Test public void losingOwnerOrAnyPlatformLockRevokesEnforcement() throws Exception {
        system.owner = false;
        assertTrue(policy.isAdmin());
        assertNotLocked();
        assertThrows(IllegalStateException.class, () -> worker(policy::disable));
        assertEquals(0, system.vpnWrites);
        assertTrue(policy.isManaged());
        system.owner = true;
        system.lockdown = false;
        assertNotLocked();
        system.lockdown = true;
        system.uninstall = false;
        assertNotLocked();
        system.uninstall = true;
        system.disabled.clear();
        assertNotLocked();
        system.disabled.add(app.getPackageName());
        system.vpn = null;
        assertNotLocked();
    }

    @Test @Config(sdk = 29)
    public void unsupportedAndroidCannotClaimCompatibilityProtection() {
        assertTrue(policy.isCompatibility());
        assertNotLocked();
    }

    @Test public void untrustedInstallCannotResumeAnApprovedTunnel() throws Exception {
        new PinStore(app).create("8K3V7J2D9R5A".toCharArray());
        assertTrue(new PinStore(app).readyForSetup());
        Policy.DnsPlan approved = policy.dnsPlan();
        EnrollmentTest.Trust.self = false;
        assertTrue(policy.isOwner());
        assertFalse(Enrollment.verifiedOwner(app));
        assertThrows(IllegalStateException.class,
                () -> worker(() -> policy.enableCompatibility(approved, true, true)));
        assertEquals(0, system.vpnWrites);
        assertEquals(0, system.dnsWrites);
        assertNull(shadowOf(app).getNextStartedService());
    }

    private void originalHost(String hostname) {
        assertTrue(journal.edit().putBoolean("restore_strict", true)
                .putString("previous_dns_host", hostname).commit());
    }

    @Test public void releaseRestoresPreviousStrictProviderAndClearsOnlyRecordedLocks() throws Exception {
        originalHost("previous.example");
        worker(policy::disable);
        assertEquals(PRIVATE_DNS_MODE_PROVIDER_HOSTNAME, system.mode);
        assertEquals("previous.example", system.host);
        assertEquals(1, system.dnsWrites);
        assertEquals(1, system.vpnWrites);
        assertNull(system.vpn);
        assertFalse(system.lockdown);
        assertFalse(system.users.hasUserRestriction(DISALLOW_CONFIG_PRIVATE_DNS));
        assertFalse(system.users.hasUserRestriction(DISALLOW_CONFIG_VPN));
        assertTrue(system.disabled.isEmpty());
        assertFalse(system.uninstall);
        assertFalse(policy.isCompatibility());
        assertFalse(policy.isManaged());
        assertFalse(journal.contains("previous_dns_host"));
        assertTrue(policy.isOwner());
    }

    @Test public void releasePreservesReplacementVpnAndLaterCustomProvider() throws Exception {
        originalHost(Policy.HOST);
        system.vpn = "another.vpn";
        system.mode = PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
        system.host = "replacement.example";
        assertNotLocked();
        worker(policy::disable);
        assertFalse(policy.isManaged());
        assertEquals("another.vpn", system.vpn);
        assertTrue(system.lockdown);
        assertEquals(0, system.vpnWrites);
        assertEquals("replacement.example", system.host);
        assertEquals(0, system.dnsWrites);
    }

    @Test public void retryRestoresPriorHostWithoutReleasingAnotherVpn() throws Exception {
        originalHost(Policy.HOST);
        system.failStrict = true;
        assertThrows(IllegalStateException.class, () -> worker(policy::disable));
        assertTrue(policy.isManaged());
        assertFalse(policy.isEnforced());
        assertEquals(Policy.HOST, journal.getString("previous_dns_host", null));
        assertEquals(1, system.vpnWrites);
        system.vpn = "another.vpn";
        system.lockdown = true;
        system.failStrict = false;
        worker(new Policy(app)::disable);
        assertFalse(policy.isManaged());
        assertEquals(Policy.HOST, system.host);
        assertEquals("another.vpn", system.vpn);
        assertTrue(system.lockdown);
        assertEquals(1, system.vpnWrites);
    }

    @Test public void monitorResumesOnlyOnOptInAndNeverStartsTheVpn() throws Exception {
        new PinStore(app).create("8K3V7J2D9R5A".toCharArray());
        shadowOf(app.getSystemService(NotificationManager.class)).setNotificationsEnabled(true);
        ShadowApplication events = shadowOf(app);
        assertFalse(WatchService.resumeIfRequested(app));
        assertNull(events.getNextStartedService());
        assertTrue(WatchService.optIn(app));
        Intent started = events.getNextStartedService();
        assertNotNull(started);
        assertEquals(WatchService.class.getName(), started.getComponent().getClassName());
        assertNull(events.getNextStartedService());
        assertEquals(0, system.vpnWrites);
        assertEquals(0, system.dnsWrites);
    }
}
