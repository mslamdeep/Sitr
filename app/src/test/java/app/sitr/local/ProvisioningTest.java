package app.sitr.local;

import static android.app.admin.DevicePolicyManager.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34, 35, 36},
        shadows = {ProvisioningTest.TestIdentity.class, ProvisioningTest.TestEnrollment.class},
        instrumentedPackages = {"app.sitr.local.EnrollmentIdentity", "app.sitr.local.Enrollment"})
public class ProvisioningTest {
    private static final String YES_MODE = "أوافق على إدارة سِتر للجهاز بالكامل";
    private static final String YES_COMPLIANCE = "فهمت، متابعة إعداد أندرويد";
    private static final String BACK = "العودة إلى معالج الإعداد دون موافقة";
    private Context app;
    private DevicePolicyManager dpm;
    private ComponentName admin;

    // Robolectric has no installed release APK. Simulate trust only in this suite.
    @Implements(className = "app.sitr.local.EnrollmentIdentity", isInAndroidSdk = false)
    public static class TestIdentity {
        static boolean trusted;
        @Implementation protected static boolean trustedSelf(Context context) { return trusted; }
    }

    @Implements(className = "app.sitr.local.Enrollment", isInAndroidSdk = false)
    public static class TestEnrollment {
        static int completions;
        @Implementation protected static void completedSetup(Context context) { completions++; }
    }

    @Before public void reset() {
        app = RuntimeEnvironment.getApplication();
        dpm = app.getSystemService(DevicePolicyManager.class);
        admin = new ComponentName(app, AdminReceiver.class);
        TestIdentity.trusted = true;
        TestEnrollment.completions = 0;
    }

    private Intent modes(Integer... values) {
        return new Intent(ACTION_GET_PROVISIONING_MODE).putIntegerArrayListExtra(
                EXTRA_PROVISIONING_ALLOWED_PROVISIONING_MODES, new ArrayList<>(Arrays.asList(values)));
    }

    private static TextView text(View node, String value) {
        if (node.getVisibility() != View.VISIBLE) return null;
        if (node instanceof TextView && value.contentEquals(((TextView) node).getText())) {
            return (TextView) node;
        }
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView child = text(group.getChildAt(i), value);
                if (child != null) return child;
            }
        }
        return null;
    }

    private static TextView find(Activity activity, String label) {
        shadowOf(Looper.getMainLooper()).idle();
        return text(activity.findViewById(android.R.id.content), label);
    }

    private static void tap(Activity activity, String label) {
        TextView button = find(activity, label);
        assertNotNull(label, button);
        assertTrue(button.getFilterTouchesWhenObscured());
        assertTrue(button.performClick());
        shadowOf(Looper.getMainLooper()).idle();
    }

    private void assertNothingApplied() {
        assertFalse(new PinStore(app).exists());
        assertFalse(new Policy(app).isManaged());
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService());
    }

    @Test public void onlyAdminPermissionProtectsTheTwoSetupEntryPoints() throws Exception {
        PackageManager packages = app.getPackageManager();
        for (String action : new String[]{ACTION_GET_PROVISIONING_MODE, ACTION_ADMIN_POLICY_COMPLIANCE}) {
            Intent intent = new Intent(action).setPackage(app.getPackageName());
            ComponentName resolved = intent.resolveActivity(packages);
            assertNotNull(resolved);
            Class<?> expected = ACTION_GET_PROVISIONING_MODE.equals(action)
                    ? GetModeActivity.class : ComplianceActivity.class;
            assertEquals(new ComponentName(app, expected), resolved);
            ActivityInfo info = packages.getActivityInfo(resolved, 0);
            assertTrue(info.exported);
            assertEquals("android.permission.BIND_DEVICE_ADMIN", info.permission);
        }
    }

    @Test public void acceptsOnlySupportedModeRequestsAndToleratesPre31Omission() {
        assertFalse(GetModeActivity.fullyManagedAllowed(null));
        assertFalse(GetModeActivity.fullyManagedAllowed(new Intent(ACTION_ADMIN_POLICY_COMPLIANCE)));
        assertEquals(Build.VERSION.SDK_INT < 31,
                GetModeActivity.fullyManagedAllowed(new Intent(ACTION_GET_PROVISIONING_MODE)));
        assertFalse(GetModeActivity.fullyManagedAllowed(modes()));
        assertFalse(GetModeActivity.fullyManagedAllowed(modes(PROVISIONING_MODE_MANAGED_PROFILE)));
        assertFalse(GetModeActivity.fullyManagedAllowed(modes(PROVISIONING_MODE_FULLY_MANAGED_DEVICE, null)));
        assertFalse(GetModeActivity.fullyManagedAllowed(new Intent(ACTION_GET_PROVISIONING_MODE)
                .putExtra(EXTRA_PROVISIONING_ALLOWED_PROVISIONING_MODES, "1")));
        assertTrue(GetModeActivity.fullyManagedAllowed(modes(PROVISIONING_MODE_MANAGED_PROFILE,
                PROVISIONING_MODE_FULLY_MANAGED_DEVICE)));
    }

    @Test public void modeRequiresConfirmationEvenAfterRecreationAndReturnsOnlyTheChoice() {
        Intent request = modes(PROVISIONING_MODE_FULLY_MANAGED_DEVICE)
                .putExtra(EXTRA_PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED, true)
                .putExtra("unrelated", "ignored");
        try (ActivityController<GetModeActivity> controller =
                     Robolectric.buildActivity(GetModeActivity.class, request).setup()) {
            controller.recreate();
            GetModeActivity activity = controller.get();
            assertFalse(activity.isFinishing());
            assertNull(shadowOf(activity).getResultIntent());
            tap(activity, YES_MODE);
            assertTrue(activity.isFinishing());
            assertEquals(Activity.RESULT_OK, shadowOf(activity).getResultCode());
            Intent choice = shadowOf(activity).getResultIntent();
            assertNotNull(choice);
            assertNotNull(choice.getExtras());
            assertEquals(1, choice.getExtras().size());
            assertEquals(PROVISIONING_MODE_FULLY_MANAGED_DEVICE, choice.getIntExtra(EXTRA_PROVISIONING_MODE, -1));
            assertFalse(choice.hasExtra(EXTRA_PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED));
            assertFalse(choice.hasExtra("unrelated"));
            assertEquals(0, TestEnrollment.completions);
            assertNothingApplied();
        }
    }

    @Test public void unsupportedOrMissingModesCannotTriggerManagedSetupOnModernAndroid() {
        org.junit.Assume.assumeTrue(Build.VERSION.SDK_INT >= 31);
        Intent request = new Intent(ACTION_GET_PROVISIONING_MODE);
        try (ActivityController<GetModeActivity> controller =
                     Robolectric.buildActivity(GetModeActivity.class, request).setup()) {
            assertNull(find(controller.get(), YES_MODE));
            assertEquals(Activity.RESULT_CANCELED, shadowOf(controller.get()).getResultCode());
            assertNull(shadowOf(controller.get()).getResultIntent());
            assertNothingApplied();
        }
    }

    @Test public void modeChecksSignatureAgainWhenUserApproves() {
        try (ActivityController<GetModeActivity> controller = Robolectric.buildActivity(
                GetModeActivity.class, modes(PROVISIONING_MODE_FULLY_MANAGED_DEVICE)).setup()) {
            assertNotNull(find(controller.get(), YES_MODE));
            TestIdentity.trusted = false;
            tap(controller.get(), YES_MODE);
            assertNull(find(controller.get(), YES_MODE));
            assertEquals(Activity.RESULT_CANCELED, shadowOf(controller.get()).getResultCode());
            assertNull(shadowOf(controller.get()).getResultIntent());
            assertNothingApplied();
        }
    }

    @Test public void complianceRejectsWrongActionEvenWhenAlreadyOwner() {
        shadowOf(dpm).setDeviceOwner(admin);
        try (ActivityController<ComplianceActivity> controller = Robolectric.buildActivity(
                ComplianceActivity.class, new Intent(ACTION_GET_PROVISIONING_MODE)).setup()) {
            assertNull(find(controller.get(), YES_COMPLIANCE));
            assertEquals(Activity.RESULT_CANCELED, shadowOf(controller.get()).getResultCode());
            assertEquals(0, TestEnrollment.completions);
            assertNothingApplied();
        }
    }

    @Test public void invalidRequestAndDeclinedConsentNeverSelectAMode() {
        try (ActivityController<GetModeActivity> controller = Robolectric.buildActivity(
                GetModeActivity.class, modes(PROVISIONING_MODE_MANAGED_PROFILE)).setup()) {
            assertNull(find(controller.get(), YES_MODE));
            tap(controller.get(), BACK);
            assertEquals(Activity.RESULT_CANCELED, shadowOf(controller.get()).getResultCode());
        }
        try (ActivityController<GetModeActivity> controller = Robolectric.buildActivity(
                GetModeActivity.class, modes(PROVISIONING_MODE_FULLY_MANAGED_DEVICE)).setup()) {
            assertNotNull(find(controller.get(), YES_MODE));
            tap(controller.get(), BACK);
            assertEquals(Activity.RESULT_CANCELED, shadowOf(controller.get()).getResultCode());
            assertNull(shadowOf(controller.get()).getResultIntent());
        }
        assertEquals(0, TestEnrollment.completions);
        assertNothingApplied();
    }

    @Test public void untrustedBuildCannotAcceptEitherStep() {
        TestIdentity.trusted = false;
        try (ActivityController<GetModeActivity> controller = Robolectric.buildActivity(
                GetModeActivity.class, modes(PROVISIONING_MODE_FULLY_MANAGED_DEVICE)).setup()) {
            assertNull(find(controller.get(), YES_MODE));
        }
        shadowOf(dpm).setDeviceOwner(admin);
        try (ActivityController<ComplianceActivity> controller = Robolectric.buildActivity(
                ComplianceActivity.class, new Intent(ACTION_ADMIN_POLICY_COMPLIANCE)).setup()) {
            assertNull(find(controller.get(), YES_COMPLIANCE));
        }
        assertEquals(0, TestEnrollment.completions);
        assertNothingApplied();
    }

    @Test public void ordinaryAdminCannotConfirmFullOwnership() {
        shadowOf(dpm).setActiveAdmin(admin);
        try (ActivityController<ComplianceActivity> controller = Robolectric.buildActivity(
                ComplianceActivity.class, new Intent(ACTION_ADMIN_POLICY_COMPLIANCE)).setup()) {
            assertNull(find(controller.get(), YES_COMPLIANCE));
            assertEquals(0, TestEnrollment.completions);
            assertNothingApplied();
        }
    }

    @Test public void complianceRechecksTrustWhenTapped() {
        shadowOf(dpm).setDeviceOwner(admin);
        try (ActivityController<ComplianceActivity> controller = Robolectric.buildActivity(
                ComplianceActivity.class, new Intent(ACTION_ADMIN_POLICY_COMPLIANCE)).setup()) {
            assertNotNull(find(controller.get(), YES_COMPLIANCE));
            TestIdentity.trusted = false;
            tap(controller.get(), YES_COMPLIANCE);
            assertNull(find(controller.get(), YES_COMPLIANCE));
            assertNotEquals(Activity.RESULT_OK, shadowOf(controller.get()).getResultCode());
            assertEquals(0, TestEnrollment.completions);
            assertNothingApplied();
        }
    }

    @Test public void trueOwnerCanAcknowledgeWithoutEnablingAnything() {
        shadowOf(dpm).setDeviceOwner(admin);
        try (ActivityController<ComplianceActivity> controller = Robolectric.buildActivity(
                ComplianceActivity.class, new Intent(ACTION_ADMIN_POLICY_COMPLIANCE)).setup()) {
            ComplianceActivity activity = controller.get();
            assertFalse(activity.isFinishing());
            assertEquals(0, TestEnrollment.completions);
            tap(activity, YES_COMPLIANCE);
            assertTrue(activity.isFinishing());
            assertEquals(Activity.RESULT_OK, shadowOf(activity).getResultCode());
            assertEquals(1, TestEnrollment.completions);
            assertNothingApplied();
        }
    }
}
