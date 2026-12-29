package app.sitr.local;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Process;
import android.os.UserManager;
import android.view.View;
import android.view.ViewGroup;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowApplication;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static app.sitr.local.PhoneActivationSession.Check.*;

/** Preflight only. No network, pairing, system commands or change of a real device. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {34, 35, 36}, shadows = EnrollmentTest.Trust.class,
        instrumentedPackages = {"app.sitr.local.EnrollmentIdentity"})
public class PhoneEligibilityTest {
    private final ComponentName admin = ComponentName.unflattenFromString(
            "com.samsung.android.kgclient/.agent.KGDeviceAdminReceiver");
    private Context app;
    private DevicePolicyManager policy;
    private UserManager users;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        policy = app.getSystemService(DevicePolicyManager.class);
        users = app.getSystemService(UserManager.class);
        shadowOf(users).setIsSystemUser(true);
        shadowOf(app.getPackageManager()).setSystemFeature(PackageManager.FEATURE_WIFI, true);
        shadowOf(app.getPackageManager()).setSystemFeature(PackageManager.FEATURE_DEVICE_ADMIN, true);
        EnrollmentTest.Trust.self = true;
        EnrollmentTest.Trust.andoff = false;
        assertTrue(PhoneActivationSession.eligible(app));
    }

    @Test public void activeAdminDoesNotImplyOwnershipOrBlockTheInitialCheck() {
        shadowOf(policy).setActiveAdmin(admin);
        assertEquals(READY, PhoneActivationSession.check(app));
        assertTrue(policy.isAdminActive(admin));
        assertFalse(Enrollment.verifiedOwner(app));
    }

    @Test public void anotherOwnerBlocksEvenWhenAnOrdinaryAdminIsPresent() {
        shadowOf(policy).setActiveAdmin(admin);
        shadowOf(policy).setDeviceOwner(new ComponentName("example.manager", "example.manager.Admin"));
        assertEquals(MANAGED, PhoneActivationSession.check(app));
    }

    @Test public void profileOwnerBlocksEvenForAnOtherwiseOrdinaryAdmin() {
        shadowOf(policy).setActiveAdmin(admin);
        shadowOf(policy).setProfileOwner(admin);
        assertEquals(MANAGED, PhoneActivationSession.check(app));
    }

    @Test public void laterRestrictionStopsTheNextStep() {
        shadowOf(users).setUserRestriction(Process.myUserHandle(),
                UserManager.DISALLOW_DEBUGGING_FEATURES, true);
        assertEquals(RESTRICTED, PhoneActivationSession.check(app));
    }

    @Test public void unverifiedSignerCannotStart() {
        EnrollmentTest.Trust.self = false;
        assertEquals(UNVERIFIED, PhoneActivationSession.check(app));
    }

    @Test public void nonSystemUserCannotStart() {
        shadowOf(users).setIsSystemUser(false);
        assertEquals(USER, PhoneActivationSession.check(app));
    }

    @Test public void sameAdminBecomingDeviceOwnerBlocksNewChecks() {
        shadowOf(policy).setActiveAdmin(admin);
        assertTrue(PhoneActivationSession.eligible(app));
        shadowOf(policy).setDeviceOwner(admin);
        assertEquals(MANAGED, PhoneActivationSession.check(app));
    }

    @Test public void additionalProfileBlocksInitialCheck() {
        shadowOf(users).addProfile(0, 10, "Work", 0);
        assertEquals(USER, PhoneActivationSession.check(app));
    }

    @Test public void deviceWithoutWifiHardwareCannotPair() {
        shadowOf(app.getPackageManager()).setSystemFeature(PackageManager.FEATURE_WIFI, false);
        assertEquals(UNSUPPORTED, PhoneActivationSession.check(app));
    }

    private static View option(View view, String id) {
        if (id.contentEquals(view.getContentDescription() == null ? "" : view.getContentDescription()))
            return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = option(group.getChildAt(i), id);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test public void personalPhoneStopsBeforePairingAndCanReadManualGuide() {
        shadowOf(policy).setActiveAdmin(admin);
        ShadowApplication.setProcessName(app.getPackageName() + ":phone_activation");
        try (var controller = Robolectric.buildActivity(PhoneActivationActivity.class).setup()) {
            View page = controller.get().findViewById(android.R.id.content);
            assertNotNull(option(page, "lab-ready"));
            assertTrue(option(page, "lab-has-accounts").performClick());
            for (String id : new String[]{"lab-ready", "lab-developer", "lab-consent",
                    "lab-pairing-code", "lab-pair", "lab-enroll"}) assertNull(option(page, id));
            assertTrue(option(page, "lab-dns-guide").performClick());
            assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing());
            assertTrue(policy.isAdminActive(admin));
            assertFalse(Enrollment.verifiedOwner(app));
        } finally {
            ShadowApplication.setProcessName(app.getPackageName());
        }
    }
}
