package app.sitr.local;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.os.UserManager;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowNetworkCapabilities;
import org.robolectric.shadows.ShadowNetworkInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static android.app.admin.DevicePolicyManager.*;
import static android.os.UserManager.DISALLOW_CONFIG_PRIVATE_DNS;
import static android.os.UserManager.DISALLOW_CONFIG_VPN;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34, 35, 36}, shadows = OwnerPolicyTest.FakeDpm.class)
public class OwnerPolicyTest {
    private Context app;
    private FakeDpm system;
    private SharedPreferences journal;
    private Policy policy;
    private final List<Boolean> probeLocks = new ArrayList<>();
    private int failAt;

    // Supply only the network result. The policy still writes and verifies every
    // setting against the fake administrator and the platform restriction shadow.
    private Policy newPolicy() {
        return new Policy(app, network -> {
            probeLocks.add(system.users.hasUserRestriction(DISALLOW_CONFIG_PRIVATE_DNS));
            return probeLocks.size() != failAt;
        });
    }

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        journal = app.getSharedPreferences("sitr_owner_policy", Context.MODE_PRIVATE);
        assertTrue(journal.edit().clear().commit());
        system = Shadow.extract(app.getSystemService(DevicePolicyManager.class));
        system.users = app.getSystemService(UserManager.class);
        system.setRestriction(DISALLOW_CONFIG_PRIVATE_DNS, false);
        system.setRestriction(DISALLOW_CONFIG_VPN, true);
        connect(ConnectivityManager.TYPE_WIFI, NetworkCapabilities.TRANSPORT_WIFI);
        policy = newPolicy();
    }

    @SuppressWarnings("deprecation")
    private void connect(int type, int transport) {
        ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
        shadowOf(cm).clearAllNetworks();
        shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED, type, 0, true, NetworkInfo.State.CONNECTED));
        assertNotNull(cm.getActiveNetwork());
        NetworkCapabilities caps = ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(transport);
        shadowOf(cm).setNetworkCapabilities(cm.getActiveNetwork(), caps);
    }

    interface Operation { void run() throws Exception; }

    private static void worker(Operation operation) throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> { operation.run(); return null; });
        new Thread(task, "policy-test").start();
        try {
            task.get(10, TimeUnit.SECONDS);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof Exception e) throw e;
            throw failure;
        }
    }

    @Test public void dnsOnlyRestoresAutomaticAndLeavesExistingVpnAlone() throws Exception {
        worker(policy::enableDnsOnly);
        assertTrue(policy.isManaged());
        assertTrue(policy.isDnsOnly());
        assertTrue(policy.isDnsLocked());
        assertTrue(policy.isEnforced());
        assertEquals(Build.VERSION.SDK_INT >= 30, policy.isAppControlProtected());
        assertTrue(policy.isUninstallProtected());
        assertEquals(Policy.HOST, system.host);
        assertEquals(Build.VERSION.SDK_INT >= 30 ? List.of(app.getPackageName()) : List.of(), system.disabled);

        // A journal entry alone is insufficient if the platform state drifts.
        system.host = "different.example";
        assertFalse(policy.isEnforced());
        system.host = Policy.HOST;
        policy = newPolicy();
        assertTrue(policy.isEnforced());
        worker(policy::disable);
        assertFalse(policy.isManaged());
        assertFalse(policy.isDnsLocked());
        assertFalse(policy.isUninstallProtected());
        assertTrue(system.disabled.isEmpty());
        assertEquals(PRIVATE_DNS_MODE_OPPORTUNISTIC, system.mode);
        assertTrue(system.users.hasUserRestriction(DISALLOW_CONFIG_VPN));
        assertForeignVpnUnchanged();
    }

    @Test public void existingProviderAndUnrelatedRestrictionsSurviveRelease() throws Exception {
        system.mode = PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
        system.host = Policy.HOST;
        system.disabled.addAll(List.of("other.package", app.getPackageName()));
        system.uninstall = true;
        worker(policy::enableDnsOnly);
        assertTrue(policy.isEnforced());
        worker(policy::releaseOwner);
        assertFalse(policy.isOwner());
        assertFalse(policy.isManaged());
        assertEquals(Policy.HOST, system.host);
        assertEquals(0, system.dnsWrites);
        assertEquals(List.of("other.package", app.getPackageName()), system.disabled);
        assertTrue(system.uninstall);
        assertForeignVpnUnchanged();
    }

    @Test public void foreignProviderAndOrdinaryAdminCannotBeOverwritten() throws Exception {
        system.mode = PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
        system.host = "different.example";
        assertThrows(IllegalStateException.class, () -> worker(policy::enableDnsOnly));
        assertEquals("different.example", system.host);
        system.mode = PRIVATE_DNS_MODE_OPPORTUNISTIC;
        system.owner = false;
        assertTrue(policy.isAdmin());
        assertThrows(IllegalStateException.class, () -> worker(policy::enableDnsOnly));
        assertFalse(policy.isManaged());
        assertEquals(0, system.dnsWrites);
        assertForeignVpnUnchanged();
    }

    @Test public void interruptedRollbackCanBeRetriedAfterRestart() throws Exception {
        system.failAfterRestriction = true;
        system.failRestore = true;
        assertThrows(IllegalStateException.class, () -> worker(policy::enableDnsOnly));
        policy = newPolicy();
        assertTrue(policy.isManaged());
        assertTrue(policy.isDnsOnly());
        assertFalse(policy.isEnforced());
        assertFalse(system.users.hasUserRestriction(DISALLOW_CONFIG_PRIVATE_DNS));
        assertEquals(Policy.HOST, system.host);
        system.failRestore = false;
        worker(policy::disable);
        assertFalse(policy.isManaged());
        assertEquals(PRIVATE_DNS_MODE_OPPORTUNISTIC, system.mode);
        assertForeignVpnUnchanged();
    }

    private void inherit(String host) {
        system.mode = PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
        system.host = host;
        system.setRestriction(DISALLOW_CONFIG_PRIVATE_DNS, true);
    }

    @Test public void explicitAdoptionNeverWritesTheProviderOrTouchesAnotherVpn() throws Exception {
        inherit(Policy.HOST);
        assertTrue(policy.hasInheritedDnsRestriction());
        assertTrue(policy.canAdoptDns());
        assertFalse(policy.isManaged());
        assertFalse(policy.isEnforced());
        worker(policy::adoptDnsOnly);
        policy = newPolicy();
        assertTrue(policy.isDnsOnly());
        assertTrue(policy.isEnforced());
        assertEquals(Build.VERSION.SDK_INT >= 30, policy.isAppControlProtected());
        assertTrue(policy.isUninstallProtected());
        assertFalse(policy.hasInheritedDnsRestriction());
        assertThrows(IllegalStateException.class, () -> worker(policy::removeInheritedDnsRestriction));
        assertEquals(0, system.dnsRestrictionWrites);
        worker(policy::disable);
        assertFalse(policy.isManaged());
        assertFalse(policy.isDnsLocked());
        assertFalse(policy.isAppControlProtected());
        assertFalse(policy.isUninstallProtected());
        assertEquals(1, system.dnsRestrictionWrites);
        assertEquals(Policy.HOST, system.host);
        assertEquals(0, system.dnsWrites);
        assertForeignVpnUnchanged();
    }

    @Test public void differentInheritedHostNeedsSeparateConsentToRelease() throws Exception {
        inherit("different.example");
        assertTrue(policy.hasInheritedDnsRestriction());
        assertFalse(policy.canAdoptDns());
        assertThrows(IllegalStateException.class, () -> worker(policy::adoptDnsOnly));
        assertThrows(IllegalStateException.class, () -> worker(policy::releaseOwner));
        assertTrue(policy.isOwner());
        assertTrue(policy.hasInheritedDnsRestriction());
        worker(policy::removeInheritedDnsRestriction);
        assertFalse(policy.hasInheritedDnsRestriction());
        assertEquals("different.example", system.host);
        assertEquals(0, system.dnsWrites);
        assertEquals(1, system.dnsRestrictionWrites);
        assertTrue(system.users.hasUserRestriction(DISALLOW_CONFIG_VPN));
        assertForeignVpnUnchanged();
    }

    @Test public void restrictionFromAnotherAdminCannotBeAdoptedOrReleased() throws Exception {
        inherit(Policy.HOST);
        system.restrictions.remove(DISALLOW_CONFIG_PRIVATE_DNS);
        assertTrue(system.users.hasUserRestriction(DISALLOW_CONFIG_PRIVATE_DNS));
        assertFalse(policy.hasInheritedDnsRestriction());
        assertFalse(policy.canAdoptDns());
        assertThrows(IllegalStateException.class, () -> worker(policy::adoptDnsOnly));
        assertThrows(IllegalStateException.class, () -> worker(policy::removeInheritedDnsRestriction));
        assertEquals(0, system.dnsRestrictionWrites);
        assertTrue(system.users.hasUserRestriction(DISALLOW_CONFIG_PRIVATE_DNS));
    }

    @Test public void failedAdoptionRollsBackOnlyNewAppProtections() {
        inherit(Policy.HOST);
        system.hostDriftOnProtection = true;
        assertThrows(IllegalStateException.class, () -> worker(policy::adoptDnsOnly));
        assertTrue(policy.hasInheritedDnsRestriction());
        assertFalse(policy.canAdoptDns());
        assertFalse(policy.isAppControlProtected());
        assertFalse(policy.isUninstallProtected());
        assertFalse(policy.isManaged());
        assertEquals(0, system.dnsRestrictionWrites);
        assertEquals(0, system.dnsWrites);
        assertForeignVpnUnchanged();
    }

    @Test public void restartBeforeAdoptionCommitNeverReleasesInheritedLock() throws Exception {
        inherit(Policy.HOST);
        if (Build.VERSION.SDK_INT >= 30) system.disabled.add(app.getPackageName());
        assertTrue(journal.edit()
                .putBoolean("managed", true).putBoolean("dns_only", true)
                .putBoolean("in_progress", true).putBoolean("app_control", true).commit());
        policy = newPolicy();
        assertTrue(policy.isManaged());
        assertFalse(policy.isEnforced());
        worker(policy::disable);
        assertFalse(policy.isAppControlProtected());
        assertTrue(policy.canAdoptDns());
        assertEquals(0, system.dnsRestrictionWrites);
        assertForeignVpnUnchanged();
    }

    private void assertForeignVpnUnchanged() {
        assertEquals("other.vpn", system.vpn);
        assertTrue(system.lockdown);
        assertTrue(system.users.hasUserRestriction(DISALLOW_CONFIG_VPN));
        assertEquals(0, system.vpnWrites);
        assertEquals(0, system.vpnRestrictionWrites);
    }

    private void enable(boolean migrate) throws Exception {
        Policy.DnsPlan approved = policy.dnsPlan();
        worker(() -> policy.enableDnsOnly(approved, migrate));
    }

    private void assertDnsOnly() {
        assertTrue(policy.isManaged());
        assertTrue(policy.isDnsOnly());
        assertFalse(policy.isLegacyVpn());
        assertTrue(policy.isDnsLocked());
        assertTrue(policy.isUninstallProtected());
        assertEquals(Build.VERSION.SDK_INT >= 30, policy.isAppControlProtected());
        assertTrue(policy.isEnforced());
        assertEquals(PRIVATE_DNS_MODE_PROVIDER_HOSTNAME, system.mode);
        assertEquals(Policy.HOST, system.host);
        assertFalse(journal.getBoolean("always_on", false));
        assertFalse(journal.getBoolean(DISALLOW_CONFIG_VPN, false));
    }

    private void assertUnlocked() {
        assertFalse(policy.isManaged());
        assertFalse(policy.isEnforced());
        assertFalse(system.users.hasUserRestriction(DISALLOW_CONFIG_PRIVATE_DNS));
        assertFalse(system.uninstall);
        assertTrue(system.disabled.isEmpty());
        assertFalse(journal.contains("previous_dns_host"));
    }

    @Test public void offTransitionsToStrictAndLocksOnlyAfterSuccessfulProbe() throws Exception {
        system.mode = PRIVATE_DNS_MODE_OFF;
        assertEquals(Policy.DnsSetup.OFF, policy.dnsPlan().mode);
        assertThrows(IllegalStateException.class, () -> worker(policy::enableDnsOnly));
        assertEquals(0, system.dnsWrites);
        enable(false);
        assertEquals(List.of(false, true), probeLocks);
        assertDnsOnly();
        policy = newPolicy();
        assertDnsOnly();
        worker(policy::disable);
        assertUnlocked();
        // DPM provides no setter for OFF. Use the system resolver after release.
        assertEquals(PRIVATE_DNS_MODE_OPPORTUNISTIC, system.mode);
        assertForeignVpnUnchanged();
    }

    @Test public void uninitializedDnsMayBeSetButUnreadableSettingsAreNeverReplaced() throws Exception {
        system.mode = PRIVATE_DNS_MODE_UNKNOWN;
        system.host = "foreign.example";
        assertEquals(Policy.DnsSetup.UNAVAILABLE, policy.dnsPlan().mode);
        assertThrows(IllegalStateException.class, () -> enable(false));
        system.host = null;
        system.rejectRead = true;
        assertEquals(Policy.DnsSetup.UNAVAILABLE, policy.dnsPlan().mode);
        assertThrows(IllegalStateException.class, () -> enable(false));
        system.rejectRead = false;
        system.mode = PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
        assertEquals(Policy.DnsSetup.UNAVAILABLE, policy.dnsPlan().mode);
        assertThrows(IllegalStateException.class, () -> enable(false));
        assertEquals(0, system.dnsWrites);
        system.mode = PRIVATE_DNS_MODE_UNKNOWN;
        assertEquals(Policy.DnsSetup.UNSET, policy.dnsPlan().mode);
        enable(false);
        assertDnsOnly();
        worker(policy::disable);
        assertEquals(PRIVATE_DNS_MODE_OPPORTUNISTIC, system.mode);
        assertForeignVpnUnchanged();
    }

    @Test public void systemRejectionOrFalseSuccessCannotLockAnOffPhone() {
        system.mode = PRIVATE_DNS_MODE_OFF;
        system.failStrict = true;
        assertThrows(IllegalStateException.class, () -> enable(false));
        system.failStrict = false;
        system.ignoreWrite = true;
        assertThrows(IllegalStateException.class, () -> enable(false));
        assertUnlocked();
        assertTrue(probeLocks.isEmpty());
        assertEquals(0, system.dnsRestrictionWrites);
        assertEquals(PRIVATE_DNS_MODE_OFF, system.mode);
        assertForeignVpnUnchanged();
    }

    @Test public void consentIsBoundToTheExactModeAndHost() throws Exception {
        Policy.DnsPlan automatic = policy.dnsPlan();
        assertEquals(Policy.DnsSetup.AUTOMATIC, automatic.mode);
        system.mode = PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
        system.host = "first.example";
        assertThrows(IllegalStateException.class, () -> worker(() -> policy.enableDnsOnly(automatic, false)));
        Policy.DnsPlan first = policy.dnsPlan();
        assertEquals(Policy.DnsSetup.OTHER_HOST, first.mode);
        system.host = "second.example";
        assertThrows(IllegalStateException.class, () -> worker(() -> policy.enableDnsOnly(first, false)));
        assertEquals(0, system.dnsWrites);
        enable(false);
        assertDnsOnly();
        assertEquals(Policy.DnsSetup.SITR_HOST, policy.dnsPlan().mode);
        worker(newPolicy()::disable);
        assertEquals("second.example", system.host);
        assertUnlocked();
        assertForeignVpnUnchanged();
    }

    @Test public void failedFirstProbeRestoresPreviousHostWithoutLocking() {
        system.mode = PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
        system.host = "previous.example";
        failAt = 1;
        assertThrows(IllegalStateException.class, () -> enable(false));
        assertEquals(List.of(false), probeLocks);
        assertEquals(0, system.dnsRestrictionWrites);
        assertEquals("previous.example", system.host);
        assertUnlocked();
        assertForeignVpnUnchanged();
    }

    @Test public void failedSecondProbeRollsBackHostAndRestrictions() {
        system.mode = PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
        system.host = "previous.example";
        failAt = 2;
        assertThrows(IllegalStateException.class, () -> enable(false));
        assertEquals(List.of(false, true), probeLocks);
        assertEquals("previous.example", system.host);
        assertUnlocked();
        assertForeignVpnUnchanged();
    }

    @Test public void externalVpnAsActiveNetworkPreventsActivationWithoutChangingIt() {
        connect(ConnectivityManager.TYPE_VPN, NetworkCapabilities.TRANSPORT_VPN);
        assertThrows(IllegalStateException.class, () -> enable(false));
        assertTrue(probeLocks.isEmpty());
        assertEquals(0, system.dnsWrites);
        assertUnlocked();
        assertForeignVpnUnchanged();
    }

    @Test public void networkChangeDuringProbeInvalidatesItsResult() {
        policy = new Policy(app, path -> {
            connect(ConnectivityManager.TYPE_MOBILE, NetworkCapabilities.TRANSPORT_CELLULAR);
            return true;
        });
        assertThrows(IllegalStateException.class, () -> enable(false));
        assertEquals(0, system.dnsRestrictionWrites);
        assertEquals(PRIVATE_DNS_MODE_OPPORTUNISTIC, system.mode);
        assertUnlocked();
        assertForeignVpnUnchanged();
    }

    @Test public void unreachablePreviousHostFallsBackToAutomaticAndCanBeRetried() throws Exception {
        system.mode = PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
        system.host = "previous.example";
        enable(false);
        system.failStrict = true;
        assertThrows(IllegalStateException.class, () -> worker(policy::disable));
        assertEquals(PRIVATE_DNS_MODE_OPPORTUNISTIC, system.mode);
        assertFalse(policy.isDnsLocked());
        assertFalse(policy.isEnforced());
        assertTrue(policy.isManaged());
        system.failStrict = false;
        worker(newPolicy()::disable);
        assertEquals("previous.example", system.host);
        assertUnlocked();
        assertForeignVpnUnchanged();
    }

    @Test public void externalDnsChangeAfterSetupIsNeverOverwrittenByRelease() throws Exception {
        system.mode = PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
        system.host = "previous.example";
        enable(false);
        int writes = system.dnsWrites;
        system.host = "new.example";
        assertFalse(policy.isEnforced());
        worker(policy::disable);
        assertEquals(writes, system.dnsWrites);
        assertEquals("new.example", system.host);
        assertUnlocked();
    }

    @Test public void appProtectionsAreRequiredWhereSupported() throws Exception {
        enable(false);
        assertDnsOnly();
        system.uninstall = false;
        assertFalse(policy.isEnforced());
        system.uninstall = true;
        system.disabled.clear();
        assertEquals(Build.VERSION.SDK_INT < 30, policy.isEnforced());
    }

    @Test @Config(sdk = {34, 35, 36})
    public void platformDeviceLockStaysSeparateFromOwnerPackages() throws Exception {
        system.deviceLock = true;
        enable(false);
        assertDnsOnly();
        assertEquals(List.of(app.getPackageName()), system.disabled);
        worker(policy::disable);
        assertUnlocked();
        assertEquals(List.of("com.android.devicelockcontroller"),
                system.getUserControlDisabledPackages(null));
    }

    @Test @Config(sdk = {34, 35, 36})
    public void incompletePackageProtectionNeverFallsBackToAWeakerMode() {
        system.disabled.add("another.admin.package");
        assertThrows(IllegalStateException.class, () -> enable(false));
        assertFalse(policy.isManaged());
        assertFalse(system.uninstall);
        assertEquals(List.of("another.admin.package"), system.disabled);
        assertFalse(system.users.hasUserRestriction(DISALLOW_CONFIG_PRIVATE_DNS));
        assertEquals(PRIVATE_DNS_MODE_OPPORTUNISTIC, system.mode);
        assertForeignVpnUnchanged();
    }

    // Recreate real upgrade journals. Version 1 used a dedicated split tunnel
    // with strict DNS, later versions used full routing and opportunistic DNS.
    private void legacy(boolean fullTunnel) {
        system.vpn = app.getPackageName();
        system.lockdown = fullTunnel;
        system.setRestriction(DISALLOW_CONFIG_PRIVATE_DNS, true);
        system.setRestriction(DISALLOW_CONFIG_VPN, true);
        SharedPreferences.Editor saved = journal.edit()
                .putBoolean("managed", true).putBoolean("always_on", true)
                .putBoolean(DISALLOW_CONFIG_VPN, true).putBoolean(DISALLOW_CONFIG_PRIVATE_DNS, true);
        if (fullTunnel) {
            saved.putBoolean("maximum", true).putBoolean("dns_only", false)
                    .putBoolean("uninstall", true);
            system.uninstall = true;
            if (Build.VERSION.SDK_INT >= 30) {
                system.disabled.add(app.getPackageName());
                saved.putBoolean("app_control", true);
            }
        } else {
            system.mode = PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
            system.host = Policy.HOST;
            saved.putBoolean("restore_auto", true);
        }
        assertTrue(saved.commit());
        policy = newPolicy();
        assertTrue(policy.isLegacyVpn());
        assertFalse(policy.isDnsOnly());
        assertFalse(policy.isEnforced());
    }

    private void assertTunnelRemoved() {
        assertNull(system.vpn);
        assertFalse(system.lockdown);
        assertFalse(system.users.hasUserRestriction(DISALLOW_CONFIG_VPN));
        assertEquals(1, system.vpnRestrictionWrites);
        assertEquals(1, system.vpnWrites);
    }

    @Test public void migrationRequiresApprovalForTheCurrentLegacyState() {
        legacy(true);
        assertThrows(IllegalStateException.class, () -> enable(false));
        assertEquals(0, system.dnsWrites);
        assertEquals(0, system.vpnWrites);
        assertEquals(0, system.vpnRestrictionWrites);
        assertEquals(app.getPackageName(), system.vpn);
        assertTrue(system.lockdown);
        assertTrue(policy.isLegacyVpn());
        assertFalse(policy.isEnforced());
    }

    @Test public void fullTunnelMigrationRestoresOriginalCustomProviderUponRelease() throws Exception {
        legacy(true);
        assertTrue(journal.edit().putBoolean("restore_strict", true)
                .putString("previous_dns_host", "previous.example").commit());
        enable(true);
        assertTunnelRemoved();
        assertDnsOnly();
        policy = newPolicy();
        assertDnsOnly();
        worker(policy::disable);
        assertTunnelRemoved();
        assertEquals("previous.example", system.host);
        assertUnlocked();
    }

    @Test public void dedicatedTunnelMigrationStillRestoresAutomaticUponRelease() throws Exception {
        legacy(false);
        enable(true);
        assertTunnelRemoved();
        assertDnsOnly();
        worker(newPolicy()::disable);
        assertEquals(PRIVATE_DNS_MODE_OPPORTUNISTIC, system.mode);
        assertTunnelRemoved();
        assertUnlocked();
    }

    @Test public void failedMigrationBeforeDnsLockNeverReinstatesFullTunnel() {
        legacy(true);
        failAt = 1;
        assertThrows(IllegalStateException.class, () -> enable(true));
        assertEquals(1, probeLocks.size());
        assertTunnelRemoved();
        assertUnlocked();
        assertEquals(PRIVATE_DNS_MODE_OPPORTUNISTIC, system.mode);
    }

    @Test public void failedMigrationAfterDnsLockNeverReinstatesFullTunnel() {
        legacy(true);
        failAt = 2;
        assertThrows(IllegalStateException.class, () -> enable(true));
        assertEquals(2, probeLocks.size());
        assertTunnelRemoved();
        assertUnlocked();
        assertEquals(PRIVATE_DNS_MODE_OPPORTUNISTIC, system.mode);
    }

    @Test public void packageUpdateMayHaveAlreadyReleasedTheTunnel() throws Exception {
        legacy(true);
        system.vpn = null;
        system.lockdown = false;
        enable(true);
        assertDnsOnly();
        assertNull(system.vpn);
        assertFalse(system.lockdown);
        assertEquals(0, system.vpnWrites);
        assertFalse(system.users.hasUserRestriction(DISALLOW_CONFIG_VPN));
    }

    @Test public void legacyReleaseNeverDisplacesAnExternalAlwaysOnVpn() throws Exception {
        legacy(true);
        system.vpn = "new.vpn";
        worker(policy::disable);
        assertEquals("new.vpn", system.vpn);
        assertTrue(system.lockdown);
        assertEquals(0, system.vpnWrites);
        assertFalse(system.users.hasUserRestriction(DISALLOW_CONFIG_VPN));
        assertUnlocked();
    }

    private void normalNetwork() {
        system.vpn = null;
        system.lockdown = false;
    }

    private void rebuild() throws Exception {
        Policy.DnsPlan approved = policy.dnsPlan();
        worker(() -> policy.rebuildDnsOnly(approved));
    }

    // Test input only, captured from the Private DNS field of pre-Family releases.
    private static final String OLD_PROVIDER = "ADULT-FILTER-DNS.CLEANBROWSING.ORG";

    private void previousInstallation(String original) throws Exception {
        normalNetwork();
        if (original != null) {
            system.mode = PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
            system.host = original;
        }
        enable(false);
        // Model the original 0.5.1 journal, preserving its recovery record.
        assertTrue(journal.edit().remove("family_filter").commit());
        system.host = OLD_PROVIDER;
        probeLocks.clear();
        policy = newPolicy();
        assertTrue(policy.dnsPlan().isPreviousFilter());
        assertTrue(policy.dnsPlan().needsChange());
        assertFalse(policy.isEnforced());
        assertTrue(system.users.hasUserRestriction(DISALLOW_CONFIG_PRIVATE_DNS));
    }

    @Test public void familyTransitionKeepsLockAndOriginalAutomaticRecovery() throws Exception {
        assertEquals("family-filter-dns.cleanbrowsing.org",Policy.HOST);
        previousInstallation(null);
        int locks = system.dnsRestrictionWrites;
        rebuild();
        assertDnsOnly();
        assertEquals(List.of(true,true),probeLocks);
        assertEquals(locks,system.dnsRestrictionWrites);
        assertTrue(journal.getBoolean("restore_auto",false));
        assertFalse(journal.contains("previous_dns_host"));
        worker(newPolicy()::disable);
        assertUnlocked();
        assertEquals(PRIVATE_DNS_MODE_OPPORTUNISTIC,system.mode);
    }

    @Test public void failedFamilyTransitionCanRetryWithoutLosingOriginalCustomDns() throws Exception {
        previousInstallation("previous.example");
        failAt=2;
        assertThrows(IllegalStateException.class,this::rebuild);
        assertEquals(OLD_PROVIDER,system.host);
        assertFalse(policy.isEnforced());
        assertTrue(system.users.hasUserRestriction(DISALLOW_CONFIG_PRIVATE_DNS));
        assertTrue(system.uninstall);
        assertEquals("previous.example",journal.getString("previous_dns_host",null));
        policy=newPolicy();
        assertTrue(policy.dnsPlan().isPreviousFilter());
        rebuild();
        assertDnsOnly();
        assertEquals("previous.example",journal.getString("previous_dns_host",null));
        worker(newPolicy()::disable);
        assertUnlocked();
        assertEquals("previous.example",system.host);
    }

    @Test public void familyUpdateCanReleaseEarlierLockBeforeRebuilding() throws Exception {
        previousInstallation(null);
        worker(policy::disable);
        assertUnlocked();
        assertEquals(PRIVATE_DNS_MODE_OPPORTUNISTIC,system.mode);
        previousInstallation("previous.example");
        worker(policy::disable);
        assertUnlocked();
        assertEquals("previous.example",system.host);
    }

    @Test public void previousNameRequiresAnExistingManagedJournalAndAnExactMatch() throws Exception {
        normalNetwork();
        inherit(OLD_PROVIDER);
        assertFalse(policy.dnsPlan().isPreviousFilter());
        assertFalse(policy.canAdoptDns());
        assertThrows(IllegalStateException.class,this::rebuild);
        assertEquals(0,system.dnsWrites);
        system.setRestriction(DISALLOW_CONFIG_PRIVATE_DNS,false);
        system.mode=PRIVATE_DNS_MODE_OPPORTUNISTIC;
        system.host=null;
        previousInstallation(null);
        Policy.DnsPlan stale=policy.dnsPlan();
        system.host=OLD_PROVIDER+".example";
        assertEquals(Policy.DnsSetup.OTHER_HOST,policy.dnsPlan().mode);
        assertThrows(IllegalStateException.class,()->worker(()->policy.rebuildDnsOnly(stale)));
        assertThrows(IllegalStateException.class,this::rebuild);
        worker(policy::disable);
        assertEquals(OLD_PROVIDER+".example",system.host);
    }

    @Test public void familyJournalDoesNotClaimAProviderChangedAfterUpgrade() throws Exception {
        previousInstallation(null);
        rebuild();
        assertDnsOnly();
        system.host=OLD_PROVIDER;
        assertFalse(policy.dnsPlan().isPreviousFilter());
        assertThrows(IllegalStateException.class,this::rebuild);
        worker(policy::disable);
        assertEquals(OLD_PROVIDER,system.host);
    }

    @Test public void explicitFreshSetupPreservesAnUnmanagedProviderThatMatchesOldName() throws Exception {
        normalNetwork();
        system.mode=PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
        system.host=OLD_PROVIDER;
        assertEquals(Policy.DnsSetup.OTHER_HOST,policy.dnsPlan().mode);
        assertThrows(IllegalStateException.class,()->worker(policy::enableDnsOnly));
        enable(false);
        assertDnsOnly();
        assertEquals(OLD_PROVIDER,journal.getString("previous_dns_host",null));
        worker(policy::disable);
        assertUnlocked();
        assertEquals(OLD_PROVIDER,system.host);
    }

    @Test public void rebuildRequiresExistingOwnerJournalAndMatchingApproval() throws Exception {
        normalNetwork();
        assertThrows(IllegalStateException.class, this::rebuild);
        enable(false);
        Policy.DnsPlan selected = policy.dnsPlan();
        assertThrows(IllegalStateException.class, () -> policy.rebuildDnsOnly(selected));
        system.owner = false;
        assertThrows(IllegalStateException.class, () -> worker(() -> policy.rebuildDnsOnly(selected)));
        system.owner = true;
        system.mode = PRIVATE_DNS_MODE_OFF;
        assertThrows(IllegalStateException.class, () -> worker(() -> policy.rebuildDnsOnly(selected)));
        assertThrows(IllegalStateException.class, () -> worker(() -> policy.rebuildDnsOnly(null)));
        assertEquals(1, system.dnsWrites);
        assertEquals(1, system.dnsRestrictionWrites);
        assertTrue(system.uninstall);
    }

    @Test public void healthyRebuildIsReadOnlyEvenOnTransientFailure() throws Exception {
        normalNetwork();
        enable(false);
        probeLocks.clear();
        java.util.Map<String, ?> snapshot = journal.getAll();
        rebuild();
        rebuild();
        failAt = 3;
        assertThrows(IllegalStateException.class, this::rebuild);
        assertEquals(List.of(true, true, true), probeLocks);
        assertEquals(snapshot, journal.getAll());
        assertEquals(1, system.dnsWrites);
        assertEquals(1, system.dnsRestrictionWrites);
        assertEquals(0, system.vpnWrites);
        assertDnsOnly();
    }

    @Test public void rebuildRestoresOnlyLostLocksAndResumesInterruptedCommit() throws Exception {
        normalNetwork();
        enable(false);
        system.setRestriction(DISALLOW_CONFIG_PRIVATE_DNS, false);
        system.uninstall = false;
        system.disabled.clear();
        assertFalse(policy.isEnforced());
        probeLocks.clear();
        rebuild();
        assertDnsOnly();
        assertEquals(List.of(false, true), probeLocks);
        assertEquals(1, system.dnsWrites);
        assertEquals(2, system.dnsRestrictionWrites);
        assertTrue(journal.edit().putBoolean("in_progress", true).commit());
        policy = newPolicy();
        assertFalse(policy.isEnforced());
        rebuild();
        assertDnsOnly();
        assertEquals(2, system.dnsRestrictionWrites);
        worker(policy::disable);
        assertUnlocked();
    }

    @Test public void repairDoesNotMistakeAnInheritedDnsLockForItsOwn() {
        normalNetwork();
        inherit(Policy.HOST);
        assertTrue(journal.edit().putBoolean("managed",true).putBoolean("dns_only",true)
                .putBoolean("in_progress",true).commit());
        assertThrows(IllegalStateException.class, this::rebuild);
        system.restrictions.remove(DISALLOW_CONFIG_PRIVATE_DNS);
        assertThrows(IllegalStateException.class, this::rebuild);
        assertTrue(system.users.hasUserRestriction(DISALLOW_CONFIG_PRIVATE_DNS));
        assertEquals(0, system.dnsWrites);
        assertEquals(0, system.dnsRestrictionWrites);
        assertFalse(system.uninstall);
    }

    @Test public void rebuildAfterInterruptedReleaseKeepsOriginalProviderForLater() throws Exception {
        normalNetwork();
        system.mode = PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
        system.host = "previous.example";
        enable(false);
        system.failStrict = true;
        assertThrows(IllegalStateException.class, () -> worker(policy::disable));
        system.failStrict = false;
        policy = newPolicy();
        assertFalse(policy.isEnforced());
        assertEquals(PRIVATE_DNS_MODE_OPPORTUNISTIC, system.mode);
        rebuild();
        assertDnsOnly();
        assertEquals("previous.example", journal.getString("previous_dns_host", null));
        worker(policy::disable);
        assertEquals("previous.example", system.host);
        assertUnlocked();
    }

    @Test public void failedRepairRestoresModeWithoutDroppingExistingLocks() throws Exception {
        normalNetwork();
        system.mode = PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
        system.host = "previous.example";
        enable(false);
        system.host = null;
        system.mode = PRIVATE_DNS_MODE_OPPORTUNISTIC;
        failAt = probeLocks.size() + 2;
        assertThrows(IllegalStateException.class, this::rebuild);
        assertEquals(PRIVATE_DNS_MODE_OPPORTUNISTIC, system.mode);
        assertEquals("previous.example", journal.getString("previous_dns_host", null));
        assertTrue(system.users.hasUserRestriction(DISALLOW_CONFIG_PRIVATE_DNS));
        assertTrue(system.uninstall);
        assertEquals(1, system.dnsRestrictionWrites);
        assertFalse(policy.isEnforced());
        rebuild();
        assertDnsOnly();
        worker(policy::disable);
        assertEquals("previous.example", system.host);
    }

    @Test public void rebuildNeverAdoptsAnExternalProviderOrForeignTunnel() throws Exception {
        normalNetwork();
        enable(false);
        system.host = "other.example";
        assertThrows(IllegalStateException.class, this::rebuild);
        assertEquals("other.example", system.host);
        system.host = Policy.HOST;
        system.vpn = "other.vpn";
        system.lockdown = true;
        assertFalse(policy.isLegacyVpnSelected());
        assertThrows(IllegalStateException.class, this::rebuild);
        assertForeignVpnUnchanged();
        normalNetwork();
        connect(ConnectivityManager.TYPE_VPN, NetworkCapabilities.TRANSPORT_VPN);
        assertThrows(IllegalStateException.class, this::rebuild);
        assertEquals(1, system.dnsWrites);
        assertEquals(1, system.dnsRestrictionWrites);
    }

    @Test public void failedLegacyRebuildRetainsSelfProtectionAndNeverRestartsVpn() throws Exception {
        legacy(true);
        assertTrue(policy.isLegacyVpnSelected());
        failAt = 1;
        assertThrows(IllegalStateException.class, this::rebuild);
        assertTunnelRemoved();
        assertFalse(policy.isLegacyVpnSelected());
        assertTrue(system.uninstall);
        assertTrue(system.users.hasUserRestriction(DISALLOW_CONFIG_PRIVATE_DNS));
        assertEquals(PRIVATE_DNS_MODE_OPPORTUNISTIC, system.mode);
        assertTrue(policy.isManaged());
        assertFalse(policy.isEnforced());
        policy = newPolicy();
        rebuild();
        assertDnsOnly();
        assertTunnelRemoved();
        worker(policy::disable);
        assertUnlocked();
    }

    @Test public void rebuildFromOsDetachedLegacyDoesNotWriteAVpnOrLiftDnsLock() throws Exception {
        legacy(true);
        normalNetwork();
        assertTrue(policy.isLegacyVpn());
        assertFalse(policy.isLegacyVpnSelected());
        rebuild();
        assertDnsOnly();
        assertEquals(0, system.vpnWrites);
        assertEquals(0, system.dnsRestrictionWrites);
        assertFalse(system.users.hasUserRestriction(DISALLOW_CONFIG_VPN));
        assertEquals(List.of(true, true), probeLocks);
    }

    @Test public void rebuildRestoresPreviousModeEvenWhenSetterFailsAfterWriting() throws Exception {
        normalNetwork();
        enable(false);
        system.host = null;
        system.mode = PRIVATE_DNS_MODE_OPPORTUNISTIC;
        system.rejectAfterStrictWrite = true;
        assertThrows(IllegalStateException.class, this::rebuild);
        assertEquals(PRIVATE_DNS_MODE_OPPORTUNISTIC, system.mode);
        assertTrue(system.users.hasUserRestriction(DISALLOW_CONFIG_PRIVATE_DNS));
        assertTrue(system.uninstall);
        assertFalse(policy.isEnforced());
        system.rejectAfterStrictWrite = false;
        rebuild();
        assertDnsOnly();
    }

    @Test public void selectedSitrVpnWinsOverIncompleteDnsOnlyJournal() throws Exception {
        normalNetwork();
        enable(false);
        system.vpn = app.getPackageName();
        system.lockdown = true;
        assertTrue(policy.isLegacyVpnSelected());
        assertTrue(policy.isLegacyVpn());
        assertFalse(policy.isEnforced());
        rebuild();
        assertDnsOnly();
        assertNull(system.vpn);
        assertFalse(system.lockdown);
        assertEquals(1, system.vpnWrites);
        assertEquals(0, system.vpnRestrictionWrites);
        assertTrue(system.users.hasUserRestriction(DISALLOW_CONFIG_VPN));
        assertEquals(1, system.dnsRestrictionWrites);
        assertEquals(1, system.dnsWrites);
    }

    @Test public void offlineRebuildDoesNotReleaseWorkingLocks() throws Exception {
        normalNetwork();
        enable(false);
        shadowOf(app.getSystemService(ConnectivityManager.class)).clearAllNetworks();
        assertThrows(IllegalStateException.class, this::rebuild);
        assertDnsOnly();
        assertEquals(1, system.dnsWrites);
        assertEquals(1, system.dnsRestrictionWrites);
    }

    @Implements(DevicePolicyManager.class)
    public static class FakeDpm {
        UserManager users;
        final Bundle restrictions = new Bundle();
        int mode = PRIVATE_DNS_MODE_OPPORTUNISTIC;
        String host, vpn = "other.vpn";
        boolean owner = true, uninstall, failRestore, failAfterRestriction;
        boolean hostDriftOnProtection, rejectRead, ignoreWrite;
        boolean lockdown = true, failStrict, rejectAfterStrictWrite;
        int vpnWrites, vpnRestrictionWrites, dnsWrites, dnsRestrictionWrites;
        boolean deviceLock;
        List<String> disabled = new ArrayList<>();

        void setRestriction(String key, boolean on) {
            restrictions.putBoolean(key, on);
            shadowOf(users).setUserRestriction(Process.myUserHandle(), key, on);
        }

        @Implementation protected boolean isAdminActive(ComponentName admin) { return true; }
        @Implementation protected boolean isDeviceOwnerApp(String name) { return owner; }
        @Implementation protected void clearDeviceOwnerApp(String name) { owner = false; }
        @Implementation protected int getGlobalPrivateDnsMode(ComponentName admin) {
            if (rejectRead) throw new SecurityException();
            return mode;
        }
        @Implementation protected String getGlobalPrivateDnsHost(ComponentName admin) { return host; }
        @Implementation protected int setGlobalPrivateDnsModeSpecifiedHost(ComponentName admin, String value) {
            dnsWrites++;
            if (failStrict) return PRIVATE_DNS_SET_ERROR_FAILURE_SETTING;
            if (ignoreWrite) return PRIVATE_DNS_SET_NO_ERROR;
            host = value;
            mode = PRIVATE_DNS_MODE_PROVIDER_HOSTNAME;
            if (rejectAfterStrictWrite) return PRIVATE_DNS_SET_ERROR_FAILURE_SETTING;
            return PRIVATE_DNS_SET_NO_ERROR;
        }
        @Implementation protected int setGlobalPrivateDnsModeOpportunistic(ComponentName admin) {
            dnsWrites++;
            if (failRestore) return PRIVATE_DNS_SET_ERROR_FAILURE_SETTING;
            if (ignoreWrite) return PRIVATE_DNS_SET_NO_ERROR;
            host = null;
            mode = PRIVATE_DNS_MODE_OPPORTUNISTIC;
            return PRIVATE_DNS_SET_NO_ERROR;
        }
        @Implementation protected Bundle getUserRestrictions(ComponentName admin) {
            return new Bundle(restrictions);
        }
        @Implementation protected void addUserRestriction(ComponentName admin, String key) {
            assertEquals(DISALLOW_CONFIG_PRIVATE_DNS, key);
            dnsRestrictionWrites++;
            setRestriction(key, true);
            if (failAfterRestriction) throw new SecurityException("Interrupted after system write");
        }
        @Implementation protected void clearUserRestriction(ComponentName admin, String key) {
            if (DISALLOW_CONFIG_VPN.equals(key)) vpnRestrictionWrites++;
            else {
                assertEquals(DISALLOW_CONFIG_PRIVATE_DNS, key);
                dnsRestrictionWrites++;
            }
            setRestriction(key, false);
        }
        @Implementation protected List<String> getUserControlDisabledPackages(ComponentName admin) {
            List<String> resolved = new ArrayList<>(disabled);
            if (deviceLock) resolved.add("com.android.devicelockcontroller");
            return resolved;
        }
        @Implementation protected void setUserControlDisabledPackages(ComponentName admin, List<String> names) {
            disabled = new ArrayList<>(names);
        }
        @Implementation protected boolean isUninstallBlocked(ComponentName admin, String name) {
            return uninstall;
        }
        @Implementation protected void setUninstallBlocked(ComponentName admin, String name, boolean value) {
            assertEquals(RuntimeEnvironment.getApplication().getPackageName(), name);
            uninstall = value;
            if (value && hostDriftOnProtection) host = "different.example";
        }
        @Implementation protected String getAlwaysOnVpnPackage(ComponentName admin) {
            return vpn;
        }
        @Implementation protected boolean isAlwaysOnVpnLockdownEnabled(ComponentName admin) {
            return lockdown;
        }
        @Implementation protected void setAlwaysOnVpnPackage(ComponentName admin, String name, boolean lockdown) {
            vpnWrites++;
            // This API may only be used to release a previous Sitr tunnel.
            assertEquals(admin.getPackageName(), vpn);
            assertNull(name);
            assertFalse(lockdown);
            this.lockdown = lockdown;
            vpn = name;
        }
    }
}
