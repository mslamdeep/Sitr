package app.sitr.local;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34, 36}, qualifiers = "ar")
public class WelcomeTest {
    private Context app;
    private SharedPreferences guide, transition, journal;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        guide = app.getSharedPreferences("sitr_first_run", Context.MODE_PRIVATE);
        transition = app.getSharedPreferences("owner_transition", Context.MODE_PRIVATE);
        journal = app.getSharedPreferences("sitr_owner_policy", Context.MODE_PRIVATE);
        for (SharedPreferences p : new SharedPreferences[]{guide, transition, journal,
                app.getSharedPreferences("checks", Context.MODE_PRIVATE),
                app.getSharedPreferences("sitr_credentials", Context.MODE_PRIVATE)}) {
            assertTrue(p.edit().clear().commit());
        }
    }

    private boolean finished() {
        return guide.getBoolean("finished", false);
    }

    private Intent launcher() {
        return new Intent(app, MainActivity.class).setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER);
    }

    private static ActivityController<MainActivity> open(Intent intent) {
        var host = Robolectric.buildActivity(MainActivity.class, intent).setup();
        shadowOf(Looper.getMainLooper()).idle();
        return host;
    }

    private Intent takeGuide(MainActivity host) {
        ShadowActivity.IntentForResult launch = shadowOf(host).getNextStartedActivityForResult();
        assertNotNull(launch);
        assertTrue(launch.requestCode >= 0);
        assertEquals(new ComponentName(app, WelcomeActivity.class), launch.intent.getComponent());
        assertNull(shadowOf(host).peekNextStartedActivityForResult());
        return launch.intent;
    }

    private static TextView find(View node, String label) {
        if (node.getVisibility() != View.VISIBLE) return null;
        if (node instanceof TextView text && label.contentEquals(text.getText())) return text;
        if (node instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView match = find(group.getChildAt(i), label);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static TextView find(Activity activity, String label) {
        return find(activity.findViewById(android.R.id.content), label);
    }

    private static void tap(Activity activity, String label) {
        TextView action = find(activity, label);
        assertNotNull(label, action);
        assertTrue(label, action.isEnabled());
        assertTrue(label, action.performClick());
        shadowOf(Looper.getMainLooper()).idle();
    }

    private void assertInformational(Activity activity) {
        assertNull(shadowOf(activity).getLastRequestedPermission());
        assertNull(shadowOf(activity).peekNextStartedActivityForResult());
        assertFalse(new Policy(app).isAdmin());
        assertTrue(journal.getAll().isEmpty());
        assertTrue(transition.getAll().isEmpty());
        assertFalse(new PinStore(app).exists());
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService());
        assertFalse(WatchService.requested(app));
    }

    @Test public void familyGuideCopiesOnlyTheAndroidHostnameWithoutTouchingSettings() {
        final String expected="family-filter-dns.cleanbrowsing.org";
        assertEquals(expected,Policy.HOST);
        android.content.ClipboardManager clipboard=app.getSystemService(android.content.ClipboardManager.class);
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("fixture","unchanged"));
        try (var controller=Robolectric.buildActivity(WelcomeActivity.class).setup()) {
            WelcomeActivity page=controller.get();
            tap(page, app.getString(R.string.family_guide));
            AlertDialog about=ShadowAlertDialog.getLatestAlertDialog();
            View root=about.getWindow().getDecorView();
            assertEquals(View.TEXT_DIRECTION_LTR,find(root,expected).getTextDirection());
            assertNotNull(find(root,app.getString(R.string.family_limits)));
            assertNotNull(find(root,app.getString(R.string.family_search)));
            assertEquals("unchanged",clipboard.getPrimaryClip().getItemAt(0).getText().toString());
            assertTrue(find(root,app.getString(R.string.family_copy)).performClick());
            assertEquals(1,clipboard.getPrimaryClip().getItemCount());
            assertEquals(expected,clipboard.getPrimaryClip().getItemAt(0).getText().toString());
            about.dismiss();
            tap(page,app.getString(R.string.guide_next));
            assertNull(find(page,app.getString(R.string.family_guide)));
            assertInformational(page);
        }
    }

    @Test public void firstLauncherOpensPrivateGuideOnlyOnceAcrossHostRecreation() throws Exception {
        ComponentName component = new ComponentName(app, WelcomeActivity.class);
        assertFalse(app.getPackageManager().getActivityInfo(component, 0).exported);
        try (var host = open(launcher())) {
            takeGuide(host.get());
            host.recreate();
            shadowOf(Looper.getMainLooper()).idle();
            assertFalse(finished());
            assertInformational(host.get());
        }
    }

    @Test public void skipReturnsToHomeAndManualReplayRemainsAvailable() {
        try (var host = open(launcher())) {
            Intent request = takeGuide(host.get());
            try (var pages = Robolectric.buildActivity(WelcomeActivity.class, request).setup()) {
                tap(pages.get(), "التالي");
                tap(pages.get(), "تخطّي الشرح");
                assertTrue(pages.get().isFinishing());
                assertEquals(Activity.RESULT_CANCELED, shadowOf(pages.get()).getResultCode());
                assertTrue(finished());
                assertInformational(pages.get());
            }
            shadowOf(host.get()).receiveResult(request, Activity.RESULT_CANCELED, null);
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog == null || !dialog.isShowing());
            assertInformational(host.get());
        }
        try (var host = open(launcher())) {
            assertNull(shadowOf(host.get()).peekNextStartedActivityForResult());
            tap(host.get(), "دليل البداية");
            Intent replay = takeGuide(host.get());
            try (var pages = Robolectric.buildActivity(WelcomeActivity.class, replay).setup()) {
                assertNotNull(find(pages.get(), "الخطوة ١ من ٤"));
                assertTrue(finished());
                assertInformational(pages.get());
            }
        }
    }

    @Test @Config(qualifiers = "ar-w320dp-h570dp-night")
    public void rotationRetainsStepAndCompletionOnlyOpensActivationOptions() {
        try (var host = open(launcher())) {
            Intent request = takeGuide(host.get());
            try (var pages = Robolectric.buildActivity(WelcomeActivity.class, request).setup()) {
                assertNotNull(find(pages.get(), "الخطوة ١ من ٤"));
                assertNotNull(find(pages.get(), "تخطّي الشرح"));
                tap(pages.get(), "التالي");
                assertNotNull(find(pages.get(), "الخطوة ٢ من ٤"));
                assertNotNull(find(pages.get(), "تخطّي الشرح"));
                tap(pages.get(), "التالي");
                pages.recreate();
                WelcomeActivity page = pages.get();
                assertNotNull(find(page, "الخطوة ٣ من ٤"));
                assertNotNull(find(page, app.getString(R.string.guide_dns)));
                assertNotNull(find(page, "تخطّي الشرح"));
                tap(page, "السابق");
                assertNotNull(find(page, "الخطوة ٢ من ٤"));
                tap(page, "التالي");
                tap(page, "التالي");
                assertNotNull(find(page, "الخطوة ٤ من ٤"));
                assertNotNull(find(page, "تخطّي الشرح"));
                assertFalse(finished());
                assertInformational(page);
                tap(page, "عرض طرق التفعيل");
                assertTrue(page.isFinishing());
                assertEquals(Activity.RESULT_OK, shadowOf(page).getResultCode());
                assertTrue(finished());
                assertInformational(page);
            }
            shadowOf(host.get()).receiveResult(request, Activity.RESULT_OK, null);
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog wizard = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(wizard);
            assertTrue(wizard.isShowing());
            assertNotNull(find(wizard.getWindow().getDecorView(), "إدارة الجهاز"));
            assertInformational(host.get());
            wizard.dismiss();
        }
    }

    @SuppressWarnings("deprecation")
    @Test @Config(sdk = 29)
    public void systemBackGoesOneStepThenLeavesWithoutMarkingComplete() {
        try (var pages = Robolectric.buildActivity(WelcomeActivity.class).setup()) {
            WelcomeActivity page = pages.get();
            tap(page, "التالي");
            page.onBackPressed();
            assertFalse(page.isFinishing());
            assertNotNull(find(page, "الخطوة ١ من ٤"));
            page.onBackPressed();
            assertTrue(page.isFinishing());
            assertEquals(Activity.RESULT_CANCELED, shadowOf(page).getResultCode());
            assertFalse(finished());
            assertInformational(page);
        }
        try (var host = open(launcher())) {
            takeGuide(host.get());
        }
    }

    private void assertNoGuide(Intent intent) {
        try (var host = open(intent)) {
            assertNull(shadowOf(host.get()).peekNextStartedActivityForResult());
            assertNotNull(find(host.get(), "دليل البداية"));
            assertFalse(finished());
        }
    }

    @Test public void notificationAndPartialLauncherIntentsLeaveFirstRunAvailable() {
        assertNoGuide(new Intent(app, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
        assertNoGuide(new Intent(app, MainActivity.class).setAction(Intent.ACTION_MAIN));
        assertNoGuide(new Intent(app, MainActivity.class).addCategory(Intent.CATEGORY_LAUNCHER));
        try (var host = open(launcher())) {
            takeGuide(host.get());
        }
    }

    @Test public void pendingTransferAndManagedInstallKeepTheirExistingState() {
        Settings.Global.putInt(app.getContentResolver(), Settings.Global.BOOT_COUNT, 3);
        assertTrue(transition.edit().putInt("boot", 3)
                .putLong("requested", SystemClock.elapsedRealtime()).commit());
        assertTrue(Enrollment.pending(app));
        assertNoGuide(launcher());
        assertTrue(Enrollment.pending(app));
        Enrollment.cancel(app);
        assertTrue(journal.edit().putBoolean("managed", true).commit());
        assertNoGuide(launcher());
        assertTrue(new Policy(app).isManaged());
    }

    @Test @Config(sdk = 34, shadows = OwnerPolicyTest.FakeDpm.class)
    public void inheritedDnsLockTakesPriorityOverWelcome() {
        OwnerPolicyTest.FakeDpm system = Shadow.extract(app.getSystemService(DevicePolicyManager.class));
        system.users = app.getSystemService(UserManager.class);
        system.setRestriction(UserManager.DISALLOW_CONFIG_PRIVATE_DNS, true);
        assertTrue(new Policy(app).hasInheritedDnsRestriction());
        assertNoGuide(launcher());
        assertTrue(new Policy(app).hasInheritedDnsRestriction());
        assertEquals(0, system.dnsRestrictionWrites);
    }
}
