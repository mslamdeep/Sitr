package app.sitr.local;

import android.app.AlertDialog;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.VpnService;
import android.os.Looper;
import android.os.UserManager;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowAlertDialog;

import java.util.Base64;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34, 36})
public class SitrTest {
    // Synthetic version 1 fixture. Generated independently of PinStore from 02947618,
    // salt bytes 00..17, PBKDF2WithHmacSHA256, 600000 iterations, 256 output bits.
    private static final String V1_SALT = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYX";
    private static final String V1_HASH = "yDBLRIztQe1K/t+fm9GXJQ/SUNXVyQXJBOtEjeOZIb8=";
    // The same JDK parameters and salt as V1, with the 12-digit paper code 029476185372.
    private static final String V2_HASH = "S0aQpIj66blDGI3UOF2T1ijBEFuI1Afts4BvaSQQNGQ=";
    private static final String STRONG_PIN = "8K3V7J2D9R5A";
    private static final String ARABIC_PIN = "٨k٣v٧j٢d٩r٥a";
    private Context app;
    private SharedPreferences credentials, journal;
    private PinStore pins;

    @Before public void startClean() {
        app = RuntimeEnvironment.getApplication();
        credentials = app.getSharedPreferences("sitr_credentials", Context.MODE_PRIVATE);
        journal = app.getSharedPreferences("sitr_owner_policy", Context.MODE_PRIVATE);
        assertTrue(credentials.edit().clear().commit());
        assertTrue(journal.edit().clear().commit());
        pins = new PinStore(app);
    }

    @Test public void freshInstallShowsNextStepAndNoBackgroundClaim() {
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View root = content(controller);
            assertNotNull(findText(root,"الحماية غير مفعّلة"));
            assertNotNull(findText(root,"عند الطلب"));
            assertNotNull(findText(root,"فحص الشبكة فقط"));
            assertNotNull(findText(root,"إعدادات DNS"));
            assertNotNull(findText(root,"ابدأ تفعيل الحماية"));
            assertNoNetworkLock(root);
            assertNoWeakMode(root);
        }
    }

    @Test public void onlyTheSystemCanBindTheOptionalTunnelAndItDoesNotStartByDefault() throws Exception {
        PackageManager packages = app.getPackageManager();
        int flags = PackageManager.MATCH_DISABLED_COMPONENTS;
        Intent vpn = new Intent(VpnService.SERVICE_INTERFACE).setPackage(app.getPackageName());
        var endpoints = packages.queryIntentServices(vpn, flags);
        assertEquals(1,endpoints.size());
        assertEquals(DnsVpnService.class.getName(),endpoints.get(0).serviceInfo.name);
        var services = packages.getPackageInfo(app.getPackageName(), flags | PackageManager.GET_SERVICES).services;
        assertNotNull(services);
        boolean monitor = false;
        for (var service : services) {
            if (DnsVpnService.class.getName().equals(service.name))
                assertEquals(android.Manifest.permission.BIND_VPN_SERVICE, service.permission);
            else assertNotEquals(android.Manifest.permission.BIND_VPN_SERVICE, service.permission);
            if (WatchService.class.getName().equals(service.name)) {
                assertFalse(service.exported);
                monitor = true;
            }
        }
        assertTrue(monitor);
        assertFalse(new Policy(app).isCompatibility());
        assertEquals(FamilyTransport.UNAVAILABLE,DnsVpnService.transport());
        assertNoServiceStarted();
    }

    private static void assertNoServiceStarted() {
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService());
    }

    @Test @Config(sdk={29,34,35,36},qualifiers="ar-w320dp-h570dp-night")
    public void privacyAndProbeConsentUseArabicInNightMode() {
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View root = content(controller);
            TextView privacy=findText(root,"الخصوصية وحدود الحماية");
            assertTrue(privacy.performClick());
            AlertDialog about=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(findText(about.getWindow().getDecorView(),"كيف أوقف الحماية؟"));
            assertEquals(app.getString(R.string.family_guide),about.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
            about.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog family=ShadowAlertDialog.getLatestAlertDialog();
            View guide=family.getWindow().getDecorView();
            assertNotNull(findText(guide,Policy.HOST));
            assertNotNull(findText(guide,app.getString(R.string.family_copy)));
            assertEquals(View.LAYOUT_DIRECTION_RTL,guide.getLayoutDirection());
            family.dismiss();
            assertNull(findText(root,"اختبار تجاوز الحجب"));
            assertTrue(findText(root,"إعدادات متقدّمة").performClick());
            assertTrue(findText(root,"اختبار تجاوز الحجب").performClick());
            AlertDialog consent=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(consent.isShowing());
            assertTrue(consent.getButton(AlertDialog.BUTTON_POSITIVE).getFilterTouchesWhenObscured());
            assertEquals("إجراء الاختبار",consent.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
            consent.cancel();
            assertNoNetworkLock(root);
        }
    }

    private void loadV1(int attempts, long retryAt) {
        assertTrue(credentials.edit().putString("salt", V1_SALT).putString("hash", V1_HASH)
                .putInt("attempts", attempts).putLong("retry", retryAt).commit());
    }

    private static View content(ActivityController<MainActivity> controller) {
        shadowOf(Looper.getMainLooper()).idle();
        return controller.get().findViewById(android.R.id.content);
    }

    private static void assertNoNetworkLock(View root) {
        assertNull(findText(root, "قفل النظام مفعّل"));
        assertNull(findText(root, "إعدادات الشبكة مقفلة"));
        assertNull(findText(root, "الحماية القصوى مفعّلة"));
        assertNull(findText(root, "حجب المواقع مفعّل"));
    }

    private static void assertNoWeakMode(View root) {
        assertNull(findText(root, "تشغيل الحجب"));
        assertNull(findText(root, "إضافة خطوة قبل الحذف"));
        assertNull(findText(root, "قفل DNS مع السماح بأي VPN"));
    }

    @Test public void upgradeAndActivityRecreationKeepV1PinWithoutStartingServices() throws Exception {
        loadV1(2, 0);
        Map<String, ?> before = credentials.getAll();
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity initial = controller.get();
            assertNull(findText(content(controller), "إنشاء رمز الحماية"));
            controller.recreate();
            assertNotSame(initial, controller.get());
            View root = content(controller);
            assertNull(findText(root, "إنشاء رمز الحماية"));
            assertNotNull(findText(root, "تغيير رمز الحماية"));
            assertNotNull(findText(root, "ابدأ تفعيل الحماية"));
            assertNull(findText(root, "تفعيل حجب المواقع"));
            assertNoWeakMode(root);
            assertNotNull(findText(root, "غير مُدار"));
            assertNoNetworkLock(root);
            assertNoServiceStarted();
            assertEquals(before, credentials.getAll());
        }
        PinStore upgraded = new PinStore(app);
        assertThrows(IllegalStateException.class, () -> upgraded.create(STRONG_PIN.toCharArray()));
        assertThrows(IllegalStateException.class, () -> upgraded.verify("02947619".toCharArray()));
        assertEquals(3, credentials.getInt("attempts", 0));
        upgraded.verify(PinStore.normalize("٠٢٩٤٧٦١٨"));
        assertTrue(upgraded.needsUpgrade());
        assertFalse(credentials.contains("attempts"));
        assertFalse(credentials.contains("retry"));
        assertEquals(V1_SALT, credentials.getString("salt", null));
        assertEquals(V1_HASH, credentials.getString("hash", null));
    }

    @Test public void numericV2PaperCodeSurvivesUpgradeWithoutRewritingCredentials() throws Exception {
        assertTrue(credentials.edit().putString("salt", V1_SALT).putString("hash", V2_HASH)
                .putInt("strength", 2).commit());
        Map<String, ?> before = credentials.getAll();
        PinStore upgraded = new PinStore(app);
        assertTrue(upgraded.readyForSetup());
        assertFalse(upgraded.needsUpgrade());
        assertThrows(IllegalStateException.class, () -> upgraded.create(STRONG_PIN.toCharArray()));
        upgraded.verify(PinStore.normalize("٠٢٩٤٧٦١٨٥٣٧٢"));
        assertEquals(before, credentials.getAll());
    }

    @Test public void upgradeDoesNotClearAnExistingLockout() {
        loadV1(9, System.currentTimeMillis() + 160_000L);
        Map<String, ?> before = credentials.getAll();
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            controller.recreate();
            assertNull(findText(content(controller), "إنشاء رمز الحماية"));
            PinStore upgraded = new PinStore(controller.get());
            assertThrows(IllegalStateException.class, () -> upgraded.verify("02947618".toCharArray()));
            assertEquals(before, credentials.getAll());
        }
    }

    @Test public void incompleteV1CredentialsCannotBeOverwrittenOrAccepted() {
        for (String missing : new String[]{"salt", "hash"}) {
            loadV1(0, 0);
            assertTrue(credentials.edit().remove(missing).commit());
            Map<String, ?> before = credentials.getAll();
            PinStore damaged = new PinStore(app);
            assertTrue(damaged.exists());
            assertThrows(IllegalStateException.class, () -> damaged.create(STRONG_PIN.toCharArray()));
            assertThrows(IllegalStateException.class, () -> damaged.verify("02947618".toCharArray()));
            assertEquals(before, credentials.getAll());
        }
    }

    @Test public void staleV1JournalDoesNotMasqueradeAsEnforcement() {
        loadV1(0, 0);
        assertTrue(journal.edit().putBoolean("managed", true).putBoolean("always_on", true)
                .putBoolean("restore_auto", true).putBoolean(UserManager.DISALLOW_CONFIG_PRIVATE_DNS, true)
                .putBoolean(UserManager.DISALLOW_CONFIG_VPN, true).commit());
        Policy policy = new Policy(app);
        assertFalse(policy.isOwner());
        assertFalse(policy.isEnforced());
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            controller.recreate();
            View root = content(controller);
            assertNoNetworkLock(root);
            assertNoWeakMode(root);
            assertNotNull(findText(root, "غير مُدار"));
            assertNotNull(findText(root, "ابدأ تفعيل الحماية"));
            assertNull(findText(root, "تفعيل حجب المواقع"));
            assertNull(findText(root, "إنشاء رمز الحماية"));
            assertNoServiceStarted();
            assertFalse(new Policy(app).isEnforced());
        }
    }

    @Test public void ordinaryAdminAndOwnerAreDifferentAndNeitherAloneIsProtection() {
        loadV1(0, 0);
        DevicePolicyManager dpm = app.getSystemService(DevicePolicyManager.class);
        ComponentName admin = new ComponentName(app, AdminReceiver.class);
        shadowOf(dpm).setActiveAdmin(admin);
        assertTrue(dpm.isAdminActive(admin));
        assertFalse(new Policy(app).isOwner());
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View root = content(controller);
            assertNotNull(findText(root, "مسؤول عادي"));
            assertNull(findText(root, "مالك الجهاز"));
            assertNull(findText(root, "تفعيل حجب المواقع"));
            assertNoWeakMode(root);
            assertNoNetworkLock(root);
            controller.pause();
            assertTrue(shadowOf(dpm).setDeviceOwner(admin));
            controller.resume();
            root = content(controller);
            assertTrue(new Policy(app).isOwner());
            assertNotNull(findText(root, "مالك الجهاز"));
            assertNull(findText(root, "مسؤول عادي"));
            assertNoWeakMode(root);
            assertNoNetworkLock(root);
            assertFalse(new Policy(app).isEnforced());
            assertNoServiceStarted();
        }
    }

    @Test public void normalizesArabicAndPersianDigitsWithoutDroppingLeadingZeroes() {
        assertArrayEquals("0123456789".toCharArray(), PinStore.normalize("٠١٢٣٤٥٦٧٨٩"));
        assertArrayEquals("0123456789".toCharArray(), PinStore.normalize("۰۱۲۳۴۵۶۷۸۹"));
        assertArrayEquals("01234567".toCharArray(), PinStore.normalize("٠1۲3٤5۶7"));
        assertEquals(16, PinStore.normalize("0123456789012345").length);
        for (String invalid : new String[]{"", "0123456", "01234567890123456", "1234 5678", "1234567x"}) {
            assertEquals(0, PinStore.normalize(invalid).length);
        }
    }

    @Test public void mixedPaperCodeNormalizesCaseAndLocalizedDigitsOnlyAtFullLength() {
        assertArrayEquals(STRONG_PIN.toCharArray(), PinStore.normalize(ARABIC_PIN));
        assertArrayEquals(STRONG_PIN.toCharArray(), PinStore.normalize("۸K۳v۷J۲d۹R۵a"));
        for (String invalid : new String[]{"8K3V7J2D9R5", "8K3V7J2D9R5A7", "8K3V7J2D9R A", "8K3V7J2D9R5!"}) {
            assertEquals(0, PinStore.normalize(invalid).length);
        }
    }

    @Test public void pinsSurviveReopeningWithoutStoringPlaintextOrPermittingOverwrite() throws Exception {
        assertFalse(pins.exists());
        assertThrows(IllegalStateException.class, () -> pins.verify("01234567".toCharArray()));
        assertThrows(IllegalStateException.class, () -> pins.create(new char[0]));
        pins.create(PinStore.normalize(ARABIC_PIN));
        assertTrue(pins.exists());
        assertFalse(pins.needsUpgrade());
        assertEquals(3, credentials.getAll().size());
        assertEquals(3, credentials.getInt("strength", 0));
        assertEquals(24, Base64.getDecoder().decode(credentials.getString("salt", "")).length);
        assertEquals(32, Base64.getDecoder().decode(credentials.getString("hash", "")).length);
        assertFalse(credentials.getAll().toString().contains(STRONG_PIN));
        PinStore reopened = new PinStore(app);
        assertThrows(IllegalStateException.class, () -> reopened.create("7D2R5V9A3J8K".toCharArray()));
        assertThrows(IllegalStateException.class, () -> reopened.verify("87654321".toCharArray()));
        assertEquals(1, credentials.getInt("attempts", 0));
        reopened.verify(STRONG_PIN.toCharArray());
        assertFalse(credentials.contains("attempts"));
        assertFalse(credentials.contains("retry"));
    }

    @Test public void fourthFailureThrottlesEvenAfterReopening() throws Exception {
        pins.create(STRONG_PIN.toCharArray());
        for (int count = 1; count <= 4; count++) {
            assertThrows(IllegalStateException.class, () -> pins.verify("99999999".toCharArray()));
            assertEquals(count, credentials.getInt("attempts", 0));
        }
        long deadline = credentials.getLong("retry", 0);
        assertTrue(deadline > System.currentTimeMillis());
        PinStore reopened = new PinStore(app);
        assertThrows(IllegalStateException.class, () -> reopened.verify(STRONG_PIN.toCharArray()));
        assertEquals(4, credentials.getInt("attempts", 0));
        assertEquals(deadline, credentials.getLong("retry", 0));
    }

    @Test public void unprovisionedDeviceCannotApplyOrReleaseOwnership() throws Exception {
        Policy policy = new Policy(app);
        assertFalse(policy.isOwner());
        // Exercise the ownership check, rather than the main-thread guard.
        FutureTask<Void> task = new FutureTask<>(() -> {
            assertNotSame(Looper.getMainLooper(), Looper.myLooper());
            assertThrows(IllegalStateException.class, () -> policy.enableDnsOnly(policy.dnsPlan(), false));
            assertThrows(IllegalStateException.class, policy::releaseOwner);
            return null;
        });
        new Thread(task, "policy-test").start();
        task.get(10, TimeUnit.SECONDS);
        assertFalse(policy.isManaged());
        assertFalse(policy.isEnforced());
        assertNoServiceStarted();
    }

    @Test public void firstLaunchShowsPinSetupWithoutStartingServices() {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        try {
            shadowOf(Looper.getMainLooper()).idle();
            View content = controller.get().findViewById(android.R.id.content);
            var brand = new java.util.ArrayList<View>();
            content.findViewsWithText(brand, "سِتر", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            assertTrue(brand.stream().anyMatch(v -> v instanceof android.widget.ImageView
                    && "سِتر".contentEquals(v.getContentDescription())
                    && ((android.widget.ImageView) v).getDrawable() != null));
            assertNoWeakMode(content);
            assertNull(findText(content, "تفعيل حجب المواقع"));
            assertNull(findText(content, "تغيير رمز الحماية"));
            TextView action = findText(content, "إنشاء رمز الحماية");
            assertNotNull(action);
            assertTrue(action.isEnabled());
            assertTrue(action.isClickable());
            assertFalse(pins.exists());
            assertNoServiceStarted();
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test public void rejectedAndCancelledSecretsAreNotSavedOrRestored() throws Exception {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            findText(content(controller), "إنشاء رمز الحماية").performClick();
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            try (var paper = new PinStrengthTest.Paper(dialog, 1)) {
                paper.acknowledge();
                EditText field = paper.inputs.get(0);
                field.setText("1234567");
                paper.submit();
                assertTrue(dialog.isShowing());
                assertNotNull(field.getError());
                dialog.cancel();
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals(0, field.length());
                paper.assertErased();
            }
            controller.recreate();
            assertNotNull(findText(content(controller), "إنشاء رمز الحماية"));
            assertTrue(credentials.getAll().isEmpty());
            assertNoServiceStarted();
        }
    }

    @Test public void pinDialogRejectsMismatchAndRequiresConfirmationBeforeSaving() throws Exception {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        try {
            View root = controller.get().findViewById(android.R.id.content);
            findText(root, "إنشاء رمز الحماية").performClick();
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog.isShowing());
            assertNotEquals(0,dialog.getWindow().getAttributes().flags &
                    android.view.WindowManager.LayoutParams.FLAG_SECURE);
            try (var paper = new PinStrengthTest.Paper(dialog, 1)) {
                assertTrue(credentials.getAll().isEmpty());
                paper.acknowledge();
                assertTrue(credentials.getAll().isEmpty());
                EditText field = paper.inputs.get(0);
                paper.submitMismatch();
                assertTrue(dialog.isShowing());
                assertNotNull(field.getError());
                assertTrue(credentials.getAll().isEmpty());
                paper.confirmInArabic();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                while ((dialog.isShowing() || !pins.exists()) && System.nanoTime() < deadline) {
                    Thread.sleep(50);
                    shadowOf(Looper.getMainLooper()).idle();
                }
                assertTrue(pins.exists());
                assertFalse(dialog.isShowing());
                assertFalse(pins.needsUpgrade());
                assertEquals(0, field.length());
                paper.verifySaved(new PinStore(app), credentials);
            }
            root = content(controller);
            assertNotNull(findText(root, "تغيير رمز الحماية"));
            assertNotNull(findText(root, "ابدأ تفعيل الحماية"));
            assertNull(findText(root, "تفعيل حجب المواقع"));
            assertNoWeakMode(root);
            assertNoNetworkLock(root);
            assertNoServiceStarted();
        } finally {
            controller.pause().stop().destroy();
        }
    }

    private static TextView findText(View root, String label) {
        if (root.getVisibility() != View.VISIBLE) return null;
        if (root instanceof TextView && label.contentEquals(((TextView) root).getText())) {
            return (TextView) root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView match = findText(group.getChildAt(i), label);
                if (match != null) return match;
            }
        }
        return null;
    }
}
