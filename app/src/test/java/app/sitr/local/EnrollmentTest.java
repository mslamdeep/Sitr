package app.sitr.local;

import android.app.admin.DeviceAdminInfo;
import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import org.robolectric.Robolectric;
import org.robolectric.shadows.ShadowAlertDialog;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.InsetDrawable;
import android.os.Looper;
import android.os.Process;
import android.os.PersistableBundle;
import android.os.UserManager;
import android.provider.Settings;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.shadows.ShadowBinder;

import java.util.Map;
import java.util.concurrent.TimeUnit;

import static app.sitr.local.EnrollmentIdentity.Manager.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 36}, qualifiers = "ar", shadows = EnrollmentTest.Trust.class,
        instrumentedPackages = {"app.sitr.local.EnrollmentIdentity"})
public class EnrollmentTest {
    private static final String STRONG_PIN = "8K3V7J2D9R5A";
    // Simulate installed identities only. Role decisions, APK signer matching, the
    // receiver's real XML and all consent/transition logic run in the application code.
    @Implements(className = "app.sitr.local.EnrollmentIdentity", isInAndroidSdk = false)
    public static class Trust {
        static boolean self, andoff;
        @Implementation protected static boolean trustedSelf(Context c) { return self; }
        @Implementation protected static boolean trustedAndoff(Context c) { return andoff; }
    }

    private Context app;
    private DevicePolicyManager dpm;
    private ComponentName target, source;
    private SharedPreferences transition, credentials, policy;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        dpm = app.getSystemService(DevicePolicyManager.class);
        target = new ComponentName(app, AdminReceiver.class);
        source = ComponentName.unflattenFromString(EnrollmentIdentity.SOURCE);
        transition = app.getSharedPreferences("owner_transition", Context.MODE_PRIVATE);
        credentials = app.getSharedPreferences("sitr_credentials", Context.MODE_PRIVATE);
        policy = app.getSharedPreferences("sitr_owner_policy", Context.MODE_PRIVATE);
        for (SharedPreferences p : new SharedPreferences[]{transition, credentials, policy,
                app.getSharedPreferences("activation_guide", Context.MODE_PRIVATE)}) {
            assertTrue(p.edit().clear().commit());
        }
        Trust.self = true;
        Trust.andoff = false;
        Settings.Global.putInt(app.getContentResolver(), Settings.Global.BOOT_COUNT, 4);
    }

    private void prepare() throws Exception {
        shadowOf(dpm).setDeviceOwner(source);
        Trust.andoff = true;
        new PinStore(app).create(STRONG_PIN.toCharArray());
        Enrollment.prepare(app);
        assertTrue(Enrollment.pending(app));
    }

    private static View exact(View v, String caption) {
        if (v instanceof TextView && caption.contentEquals(((TextView) v).getText())) return v;
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = exact(group.getChildAt(i), caption);
                if (child != null) return child;
            }
        }
        return null;
    }

    private static View wizard(MainActivity host, String entry) {
        View open = exact(host.findViewById(android.R.id.content), entry);
        assertNotNull(open);
        open.performClick();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog.isShowing());
        return dialog.getWindow().getDecorView();
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test public void launcherAndShortcutsUseTheSameInsetShield() throws Exception {
        assertEquals(R.mipmap.ic_sitr_launcher, app.getApplicationInfo().icon);
        AdaptiveIconDrawable icon = (AdaptiveIconDrawable) app.getDrawable(R.mipmap.ic_sitr_launcher);
        assertNotNull(icon.getBackground());
        InsetDrawable foreground = (InsetDrawable) icon.getForeground();
        foreground.setBounds(0, 0, 108, 108);
        BitmapDrawable shield = (BitmapDrawable) foreground.getDrawable();
        assertEquals(2 * 54, shield.getBounds().left + shield.getBounds().right);
        assertTrue(shield.getBounds().width() >= 64 && shield.getBounds().width() <= 68);
        assertEquals(shield.getBitmap().getWidth(), shield.getBitmap().getHeight());
        assertTrue(shield.getBitmap().hasAlpha());
        assertEquals(0, android.graphics.Color.alpha(shield.getBitmap().getPixel(0, 0)));
        assertTrue(android.graphics.Color.alpha(shield.getBitmap().getPixel(
                shield.getBitmap().getWidth() / 2, shield.getBitmap().getHeight() / 2)) > 240);
        if (android.os.Build.VERSION.SDK_INT >= 33) assertNotNull(icon.getMonochrome());
        int count = 0;
        try (var xml = app.getResources().getXml(R.xml.search_shortcuts)) {
            while (xml.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (xml.getEventType() != org.xmlpull.v1.XmlPullParser.START_TAG
                        || !"shortcut".equals(xml.getName())) continue;
                assertEquals(R.mipmap.ic_sitr_launcher, xml.getAttributeResourceValue(
                        "http://schemas.android.com/apk/res/android", "icon", 0));
                count++;
            }
        }
        assertEquals(2, count);
    }

    @Test public void connectionMenuAndLauncherWorkBeforeAndAfterEnrollment() throws Exception {
        String caption = app.getString(R.string.connection_shortcut);
        boolean found = false;
        try (var xml = app.getResources().getXml(R.xml.search_shortcuts)) {
            while (xml.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (xml.getEventType() == org.xmlpull.v1.XmlPullParser.START_TAG && "intent".equals(xml.getName())
                        && ConnectionActivity.class.getName().equals(xml.getAttributeValue(
                                "http://schemas.android.com/apk/res/android", "targetClass"))) found = true;
            }
        }
        assertTrue(found);
        for (boolean managed : new boolean[]{false, true}) {
            if (managed) shadowOf(dpm).setDeviceOwner(target);
            try (var home = Robolectric.buildActivity(MainActivity.class).setup()) {
                assertTrue(exact(home.get().findViewById(android.R.id.content), caption).performClick());
                Intent request = shadowOf(home.get()).getNextStartedActivity();
                assertEquals(new ComponentName(app, ConnectionActivity.class), request.getComponent());
                assertEquals(Intent.ACTION_MAIN, request.getAction());
                try (var controller = Robolectric.buildActivity(ConnectionActivity.class, request).setup()) {
                    View content = controller.get().findViewById(android.R.id.content);
                    assertNotNull(exact(content, "فتح «حول الهاتف»"));
                    assertNotNull(exact(content, "فتح خيارات المطوّر"));
                    assertNull(shadowOf(controller.get()).getNextStartedActivity());
                }
            }
        }
        assertNoPolicyApplied();
    }

    @Test @Config(sdk = 36, qualifiers = "ar-w320dp-h570dp-night")
    public void connectionLinksOnlySelectInstructionsUntilTapped() {
        shadowOf(app.getPackageManager()).setSystemFeature(PackageManager.FEATURE_WIFI, true);
        for (String path : new String[]{"about","usb","wifi"}) {
            Intent request = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("sitr://setup/" + path))
                    .putExtra("action",Settings.ACTION_SETTINGS);
            try (var controller = Robolectric.buildActivity(ConnectionActivity.class, request).setup()) {
                ConnectionActivity page = controller.get();
                assertNull(shadowOf(page).getNextStartedActivity());
                boolean about = "about".equals(path);
                View content = page.findViewById(android.R.id.content);
                assertNotNull(exact(content, about ? "إظهار خيارات المطوّر" :
                        "wifi".equals(path) ? "التصحيح اللاسلكي" : "تصحيح أخطاء \u2066USB\u2069"));
                assertTrue(exact(content, about ? "فتح «حول الهاتف»" : "فتح خيارات المطوّر").performClick());
                Intent opened = shadowOf(page).getNextStartedActivity();
                assertEquals(about ? Settings.ACTION_DEVICE_INFO_SETTINGS :
                        Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, opened.getAction());
                assertNull(opened.getExtras());
                assertNull(opened.getData());
            }
        }
        for (String uri : new String[]{"sitr://setup/about?auto=1","sitr://setup/usb#Intent",
                "sitr://other/wifi","sitr://setup/%75sb","sitr://setup/usb/extra","sitr://setup/open"}) {
            Intent invalid = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri));
            try (var controller = Robolectric.buildActivity(ConnectionActivity.class, invalid).create()) {
                assertTrue(controller.get().isFinishing());
                assertNull(shadowOf(controller.get()).getNextStartedActivity());
            }
        }
        assertNoPolicyApplied();
    }

    @Test public void connectionShortcutRechecksRestrictionsAtClick() {
        Intent request = new Intent(Intent.ACTION_MAIN);
        try (var controller = Robolectric.buildActivity(ConnectionActivity.class,request).setup()) {
            View content = controller.get().findViewById(android.R.id.content);
            View button = exact(content, "فتح خيارات المطوّر");
            shadowOf(app.getSystemService(UserManager.class)).setUserRestriction(Process.myUserHandle(),
                    UserManager.DISALLOW_DEBUGGING_FEATURES, true);
            assertTrue(button.performClick());
            assertNotNull(exact(content,app.getString(R.string.guide_windows_restricted)));
            assertNull(exact(content,"فتح خيارات المطوّر"));
            assertNull(shadowOf(controller.get()).getNextStartedActivity());
        }
        assertNoPolicyApplied();
    }

    @Test public void firstConnectionGoesStraightToInstructionsAndKeepsTheFullGuide() {
        app.getSharedPreferences("sitr_first_run", Context.MODE_PRIVATE).edit().clear().commit();
        Intent first = new Intent(app, WelcomeActivity.class).putExtra(WelcomeActivity.CONNECT, true);
        try (var pages = Robolectric.buildActivity(WelcomeActivity.class, first).setup()) {
            org.junit.Assume.assumeTrue(OwnershipWizard.phoneOption(pages.get(), "PhoneActivationActivity") == null);
            View home = pages.get().findViewById(android.R.id.content);
            assertTrue(exact(home, "التوصيل بالكابل").performClick());
            Intent choice = shadowOf(pages.get()).getNextStartedActivity();
            assertEquals(new ComponentName(app, ActivationGuideActivity.class), choice.getComponent());
            try (var steps = Robolectric.buildActivity(ActivationGuideActivity.class, choice).setup()) {
                View page = steps.get().findViewById(android.R.id.content);
                assertNotNull(exact(page, "فتح «حول الهاتف»"));
                assertNull(exact(page, "التوصيل بالكابل"));
                assertNull(shadowOf(steps.get()).getNextStartedActivity());
                assertTrue(exact(page, "السابق").performClick());
                assertTrue(steps.get().isFinishing());
            }
            assertTrue(exact(home, "دليل البداية").performClick());
            assertNotNull(exact(pages.get().findViewById(android.R.id.content), "التالي"));
        }
        assertNoPolicyApplied();
    }

    @Test public void windowsGuideRechecksManagerWithoutGrantingPrivileges() {
        Settings.Global.putInt(app.getContentResolver(),Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,0);
        int debugging = Settings.Global.getInt(app.getContentResolver(),Settings.Global.ADB_ENABLED,0);
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity host = controller.get();
            View wizard = wizard(host,"ابدأ تفعيل الحماية");
            assertNotNull(exact(wizard,"إعداد رمز QR لجهاز جديد"));
            assertTrue(exact(wizard,"التفعيل من ويندوز").performClick());
            Intent request = shadowOf(host).getNextStartedActivity();
            assertEquals(new ComponentName(app, ActivationGuideActivity.class),request.getComponent());
            try (var pages = Robolectric.buildActivity(ActivationGuideActivity.class, request).setup()) {
                ActivationGuideActivity help = pages.get();
                View content = help.findViewById(android.R.id.content);
                assertNotNull(exact(content,app.getString(R.string.guide_windows_limit)));
                assertTrue(app.getString(R.string.guide_windows_pc).contains("Sitr-Activator.exe"));
                assertNotNull(exact(content,app.getString(R.string.guide_windows_pc)));
                assertNull(shadowOf(help).getNextStartedActivity());
                assertTrue(exact(content,"التوصيل بالكابل").performClick());
                assertTrue(exact(content,"فتح «حول الهاتف»").performClick());
                assertEquals(Settings.ACTION_DEVICE_INFO_SETTINGS,shadowOf(help).getNextStartedActivity().getAction());
                pages.pause().resume();
                assertTrue(exact(content,"خيارات المطوّر ظاهرة عندي").performClick());
                assertNotNull(exact(content, app.getString(R.string.guide_windows_usb)));
                assertTrue(exact(content,"فتح خيارات المطوّر").performClick());
                assertEquals(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,shadowOf(help).getNextStartedActivity().getAction());
                assertEquals(debugging,Settings.Global.getInt(app.getContentResolver(),Settings.Global.ADB_ENABLED,0));
                assertEquals(NO_VISIBLE_OWNER,EnrollmentIdentity.manager(app));
                assertTrue(transition.getAll().isEmpty());
                assertNoPolicyApplied();
                shadowOf(dpm).setDeviceOwner(target);
                pages.pause().resume();
                assertTrue(help.isFinishing());
                assertEquals(android.app.Activity.RESULT_OK,shadowOf(help).getResultCode());
                shadowOf(host).receiveResult(request, shadowOf(help).getResultCode(), null);
            }
            AlertDialog updated = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(updated.isShowing());
            View refreshed = updated.getWindow().getDecorView();
            assertNotNull(exact(refreshed,"أكّد أندرويد أن سِتر مالك الجهاز"));
            assertNull(exact(refreshed,"التفعيل من ويندوز"));
            assertTrue(credentials.getAll().isEmpty());
            assertNoPolicyApplied();
            updated.dismiss();
        }
    }

    @Test public void welcomeShowsWindowsOnlyForUnmanagedDeviceOnEnrollmentStep() {
        try (var controller = Robolectric.buildActivity(WelcomeActivity.class).setup()) {
            WelcomeActivity host = controller.get();
            View root = host.findViewById(android.R.id.content);
            View entry = exact(root,"التفعيل من ويندوز");
            assertEquals(View.GONE,entry.getVisibility());
            assertTrue(exact(root,"التالي").performClick());
            assertEquals(View.VISIBLE,entry.getVisibility());
            assertTrue(entry.performClick());
            Intent request = shadowOf(host).getNextStartedActivity();
            assertEquals(new ComponentName(app,ActivationGuideActivity.class),request.getComponent());
            shadowOf(dpm).setDeviceOwner(source);
            controller.pause().resume();
            assertEquals(View.GONE,entry.getVisibility());
            assertFalse(host.isFinishing());
            assertNull(shadowOf(host).getNextStartedActivity());
            assertTrue(transition.getAll().isEmpty());
            assertNoPolicyApplied();
        }
    }

    @Test @Config(sdk = {34, 35, 36}, qualifiers = "ar-w320dp-h570dp-night")
    public void wirelessGuideResumesOnLauncherButNeverStoresSecretsOrConfirmsOwnership() throws Exception {
        shadowOf(app.getPackageManager()).setSystemFeature(PackageManager.FEATURE_WIFI, true);
        assertFalse(app.getPackageManager().getActivityInfo(
                new ComponentName(app, ActivationGuideActivity.class),0).exported);
        try (var controller = Robolectric.buildActivity(ActivationGuideActivity.class).setup()) {
            View page = controller.get().findViewById(android.R.id.content);
            assertTrue(exact(page, "الاتصال لاسلكيًا").performClick());
            assertTrue(exact(page, "خيارات المطوّر ظاهرة عندي").performClick());
            assertNotNull(exact(page, app.getString(R.string.guide_windows_pair)));
            assertTrue(exact(page, "شغّلت التصحيح اللاسلكي").performClick());
            controller.recreate();
            View restored = controller.get().findViewById(android.R.id.content);
            assertNotNull(exact(restored, app.getString(R.string.guide_windows_code)));
            assertNotNull(exact(restored, "تبقّت خطوة واحدة"));
        }
        assertEquals(Map.of("pending", true, "step", 3, "wireless", true),
                app.getSharedPreferences("activation_guide", Context.MODE_PRIVATE).getAll());
        Intent launcher = new Intent(app, MainActivity.class).setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER);
        try (var home = Robolectric.buildActivity(MainActivity.class, launcher).setup()) {
            Intent request = shadowOf(home.get()).getNextStartedActivityForResult().intent;
            assertEquals(new ComponentName(app, ActivationGuideActivity.class), request.getComponent());
            try (var controller = Robolectric.buildActivity(ActivationGuideActivity.class,request).setup()) {
                View page = controller.get().findViewById(android.R.id.content);
                assertTrue(exact(page,"ظهر هاتفي في المساعد").performClick());
                assertNotNull(exact(page,"بانتظار نتيجة الفحص"));
                assertNull(exact(page,app.getString(R.string.guide_windows_check)));
                assertTrue(exact(page,"إعادة فحص الملكية").performClick());
                assertFalse(controller.get().isFinishing());
                assertTrue(exact(page,"إغلاق").performClick());
                assertFalse(ActivationGuideActivity.resumeIfPending(home.get()));
            }
        }
        assertEquals(NO_VISIBLE_OWNER, EnrollmentIdentity.manager(app));
        assertTrue(credentials.getAll().isEmpty());
        assertNoPolicyApplied();
    }

    @Test public void restrictedDebuggingStopsGuideAndUnsupportedDevicesOmitWireless() {
        shadowOf(app.getPackageManager()).setSystemFeature(PackageManager.FEATURE_WIFI, false);
        try (var controller = Robolectric.buildActivity(ActivationGuideActivity.class).setup()) {
            View page = controller.get().findViewById(android.R.id.content);
            assertNull(exact(page,"الاتصال لاسلكيًا"));
            assertTrue(exact(page,"التوصيل بالكابل").performClick());
            UserManager users = app.getSystemService(UserManager.class);
            shadowOf(users).setUserRestriction(Process.myUserHandle(), UserManager.DISALLOW_DEBUGGING_FEATURES, true);
            controller.pause().resume();
            assertNotNull(exact(page,app.getString(R.string.guide_windows_restricted)));
            assertNull(exact(page,"فتح «حول الهاتف»"));
            assertNull(shadowOf(controller.get()).getNextStartedActivity());
        }
        assertNoPolicyApplied();
    }

    @Test public void computerContactAdvancesInstructionsOnlyAndLiveOwnerExits() {
        SetupStatus channel = Robolectric.buildContentProvider(SetupStatus.class).create().get();
        try (var controller = Robolectric.buildActivity(ActivationGuideActivity.class).setup()) {
            View page = controller.get().findViewById(android.R.id.content);
            assertNotNull(exact(page,"التوصيل بالكابل"));
            ShadowBinder.setCallingUid(Process.SHELL_UID);
            channel.call("guide_blocked_wifi",null,null);
            ShadowBinder.setCallingUid(Process.myUid());
            shadowOf(Looper.getMainLooper()).idleFor(3,TimeUnit.SECONDS);
            assertNotNull(exact(page,"توقّف التفعيل مؤقتًا"));
            assertNotNull(exact(page,app.getString(R.string.guide_windows_forget)));
            assertFalse(Enrollment.verifiedOwner(app));
            // Cached navigation outlives the 45-second hint. Never infer clearance on expiry.
            shadowOf(Looper.getMainLooper()).idleFor(48,TimeUnit.SECONDS);
            assertNotNull(exact(page,"بانتظار نتيجة الفحص"));
            assertNull(exact(page,app.getString(R.string.guide_windows_check)));
            assertNotNull(exact(page,app.getString(R.string.guide_windows_forget)));
            ShadowBinder.setCallingUid(Process.SHELL_UID);
            channel.call("guide",null,null);
            ShadowBinder.setCallingUid(Process.myUid());
            shadowOf(Looper.getMainLooper()).idleFor(3,TimeUnit.SECONDS);
            assertNotNull(exact(page,"اتصل المساعد. راجع نتيجة الفحص على الكمبيوتر."));
            assertNull(exact(page,"توقّف التفعيل مؤقتًا"));
            assertNotNull(exact(page,app.getString(R.string.guide_windows_finish)));
            assertFalse(controller.get().isFinishing());
            assertFalse(Enrollment.verifiedOwner(app));
            ShadowBinder.setCallingUid(Process.SHELL_UID);
            channel.call("end",null,null);
            ShadowBinder.setCallingUid(Process.myUid());
            shadowOf(Looper.getMainLooper()).idleFor(3,TimeUnit.SECONDS);
            assertNotNull(exact(page,"بانتظار نتيجة الفحص"));
            assertNull(exact(page,app.getString(R.string.guide_windows_check)));
            shadowOf(dpm).setDeviceOwner(target);
            shadowOf(Looper.getMainLooper()).idleFor(3,TimeUnit.SECONDS);
            assertTrue(controller.get().isFinishing());
            assertTrue(transition.getAll().isEmpty());
            assertNoPolicyApplied();
        } finally {
            ShadowBinder.setCallingUid(Process.SHELL_UID);
            channel.call("end",null,null);
            ShadowBinder.setCallingUid(Process.myUid());
        }
    }

    @Test public void desktopAndPhoneRequireAValidIdentityAndACompletePin() {
        shadowOf(dpm).setDeviceOwner(target);
        Policy current=new Policy(app);
        PinStore pin=new PinStore(app);
        RouteChecks checks=RouteChecks.of(app);
        assertTrue(credentials.edit().putInt("strength",2).putString("salt","invalid").commit());
        SetupStatus.Reading partial=new SetupStatus.Reading(app,current,pin,checks);
        assertEquals("unknown",partial.pin);
        assertFalse(partial.protectedNow());
        assertEquals("v2_unknown_off_down_unknown",partial.progress());
        Trust.self=false;
        SetupStatus.Reading untrusted=new SetupStatus.Reading(app,current,pin,checks);
        assertTrue(untrusted.owner);
        assertFalse(untrusted.trusted);
        assertFalse(untrusted.protectedNow());
        assertEquals("not_owner",untrusted.progress());
        try (var home=Robolectric.buildActivity(MainActivity.class).setup()) {
            View page=home.get().findViewById(android.R.id.content);
            assertNotNull(exact(page,"تعذّر تأكيد هوية سِتر"));
            assertNull(exact(page,"حجب المواقع مفعّل"));
            assertNull(exact(page,"تفعيل حجب المواقع"));
            assertNoPolicyApplied();
        }
    }

    @Test @Config(shadows = PrivateDns.class)
    public void assistantRecognizesLegacyLockButOnlyPhoneCanAuthorizeMigration() throws Exception {
        shadowOf(dpm).setDeviceOwner(target);
        PrivateDns.mode = DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC;
        PrivateDns.writes = 0;
        new PinStore(app).create(STRONG_PIN.toCharArray());
        assertTrue(policy.edit().putBoolean("managed",true).putBoolean("maximum",true)
                .putBoolean("always_on",true).putBoolean(UserManager.DISALLOW_CONFIG_VPN,true)
                .putBoolean(UserManager.DISALLOW_CONFIG_PRIVATE_DNS,true).commit());
        Map<String, ?> originalLock = policy.getAll(), originalPin = credentials.getAll();
        SetupStatus channel = Robolectric.buildContentProvider(SetupStatus.class).create().get();
        var uri = android.net.Uri.parse("content://app.sitr.local.setup/v2");
        ShadowBinder.setCallingUid(Process.SHELL_UID);
        try {
            channel.call("follow",null,null);
            try (var row = channel.query(uri,null,null,null,null)) {
                assertTrue(row.moveToFirst());
                assertEquals(1,row.getColumnCount());
                assertEquals("v2_ready_legacy_down_unknown",row.getString(0));
                assertFalse(row.moveToNext());
            }
            channel.call("end",null,null);
            try (var row = channel.query(uri,null,null,null,null)) {
                assertTrue(row.moveToFirst());
                assertEquals("unavailable",row.getString(0));
            }
        } finally {
            ShadowBinder.setCallingUid(Process.myUid());
        }
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity host = controller.get();
            View consent = wizard(host, "إعادة بناء الحماية");
            assertNotNull(exact(consent, "إعادة بناء الحماية"));
            assertNotNull(exact(consent, "ماذا سيبقى؟"));
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog auth = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(auth.isShowing());
            assertNotNull(exact(auth.getWindow().getDecorView(), PinDialog.ACK));
            auth.cancel();
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(shadowOf(host).getNextStartedActivity());
            assertNull(exact(host.findViewById(android.R.id.content), "حجب المواقع مفعّل"));
        }
        assertEquals(0,PrivateDns.writes);
        assertTrue(Enrollment.verifiedOwner(app));
        assertFalse(new Policy(app).isEnforced());
        assertEquals(originalLock,policy.getAll());
        assertEquals(originalPin,credentials.getAll());
        assertTrue(transition.getAll().isEmpty());
    }

    @Test @Config(shadows = PrivateDns.class)
    public void rebuildFromComputerIsLimitedToLiveSessionAndStillRequiresPaperCode() throws Exception {
        shadowOf(dpm).setDeviceOwner(target);
        PrivateDns.mode=DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC;
        PrivateDns.writes=0;
        new PinStore(app).create(STRONG_PIN.toCharArray());
        assertTrue(policy.edit().putBoolean("managed",true).putBoolean("dns_only",true)
                .putBoolean("in_progress",true).commit());
        Map<String, ?> original=policy.getAll(), originalPin=credentials.getAll();
        SetupStatus channel=Robolectric.buildContentProvider(SetupStatus.class).create().get();
        Intent intent=new Intent(app, MainActivity.class).setAction(MainActivity.REBUILD);
        try (var first=Robolectric.buildActivity(MainActivity.class,intent).setup()) {
            assertFalse(MainActivity.promptOpen());
            View home=first.get().findViewById(android.R.id.content);
            assertNotNull(exact(home,"إعادة بناء الحماية"));
            assertNull(exact(home,"حجب المواقع مفعّل"));
        }
        var uri=android.net.Uri.parse("content://app.sitr.local.setup/v2");
        ShadowBinder.setCallingUid(Process.SHELL_UID);
        try {
            channel.call("follow",null,null);
            try(var row=channel.query(uri,null,null,null,null)){
                assertTrue(row.moveToFirst());
                assertEquals("v2_ready_repair_down_unknown",row.getString(0));
            }
            try (var launched=Robolectric.buildActivity(MainActivity.class,intent).setup()) {
                shadowOf(Looper.getMainLooper()).idle();
                assertTrue(MainActivity.promptOpen());
                AlertDialog consent=ShadowAlertDialog.getLatestAlertDialog();
                assertNotNull(exact(consent.getWindow().getDecorView(),"ماذا سيبقى؟"));
                launched.newIntent(intent);
                assertSame(consent,ShadowAlertDialog.getLatestAlertDialog());
                consent.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                shadowOf(Looper.getMainLooper()).idle();
                assertTrue(PinDialog.showing());
                try(var row=channel.query(uri,null,null,null,null)){
                    assertTrue(row.moveToFirst());
                    assertEquals("v2_ready_busy_down_testing",row.getString(0));
                }
                ShadowAlertDialog.getLatestAlertDialog().cancel();
                shadowOf(Looper.getMainLooper()).idle();
                assertFalse(MainActivity.promptOpen());
                channel.call("end",null,null);
                assertFalse(SetupStatus.assistantActive());
            }
        } finally {
            channel.call("end",null,null);
            ShadowBinder.setCallingUid(Process.myUid());
        }
        assertEquals(original,policy.getAll());
        assertEquals(originalPin,credentials.getAll());
        assertEquals(0,PrivateDns.writes);
        assertTrue(Enrollment.verifiedOwner(app));
    }

    @Test @Config(shadows = PrivateDns.class)
    public void updateReviewUsesActualVpnSelectionAndCannotPersistAnUnverifiedResult() throws Exception {
        shadowOf(dpm).setDeviceOwner(target);
        PrivateDns.mode=DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC;
        new PinStore(app).create(STRONG_PIN.toCharArray());
        assertTrue(policy.edit().putBoolean("managed",true).putBoolean("always_on",true).commit());
        SharedPreferences state=app.getSharedPreferences("checks", Context.MODE_PRIVATE);
        assertTrue(state.edit().putLong("verified_version",-2).commit());
        SitrApplication sitr=(SitrApplication)app;
        assertTrue(sitr.reviewPending());
        try {
            PrivateDns.selectedVpn=app.getPackageName();
            SetupStatus.Reading old=new SetupStatus.Reading(app,new Policy(app),new PinStore(app),RouteChecks.of(app));
            assertTrue(old.oldVpn);
            assertEquals("v2_ready_oldvpn_down_unknown",old.progress());
            PrivateDns.selectedVpn="other.provider";
            SetupStatus.Reading saved=new SetupStatus.Reading(app,new Policy(app),new PinStore(app),RouteChecks.of(app));
            assertFalse(saved.oldVpn);
            assertEquals("v2_ready_legacy_down_unknown",saved.progress());
            sitr.reviewed(saved);
            assertTrue(sitr.reviewPending());
            assertEquals(-2,state.getLong("verified_version",-1));
        } finally {
            PrivateDns.selectedVpn=null;
            state.edit().remove("verified_version").commit();
        }
    }

    @Test public void ownerWithoutEnrollmentRecordDoesNotAssumeAWindowsOrigin() {
        shadowOf(dpm).setDeviceOwner(target);
        String status = Enrollment.origin(app);
        assertFalse(status.isEmpty());
        assertFalse(status.contains("ويندوز"));
        assertFalse(status.contains("غير معروفة"));
        Enrollment.completedSetup(app);
        assertTrue(Enrollment.origin(app).contains("الإعداد الأولي"));
        Enrollment.completedTransfer(app);
        assertTrue(Enrollment.origin(app).contains("نقل الإدارة"));
        assertNoPolicyApplied();
    }

    @Test public void guideDoesNotOfferUnverifiedTransferOrConfuseQrWithEnrollment() {
        shadowOf(dpm).setDeviceOwner(source);
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View page = wizard(controller.get(), "ابدأ تفعيل الحماية");
            assertNotNull(exact(page, "تعذّر التحقق من نسخة Andoff"));
            assertNull(exact(page, EnrollmentIdentity.TARGET));
            assertNull(exact(page, "نسخ المكوّن وفتح Andoff"));
            exact(page, "إعداد رمز QR لجهاز جديد").performClick();
            assertEquals(new ComponentName(app, QrSetupActivity.class),
                    shadowOf(controller.get()).getNextStartedActivity().getComponent());
            assertFalse(Enrollment.verifiedOwner(app));
            assertFalse(Enrollment.pending(app));
            assertNoPolicyApplied();
        }
    }

    @Test public void approvedGuideAllowsLocalCancellationBeforeManagerLaunch() throws Exception {
        prepare();
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View page = wizard(controller.get(), "ابدأ تفعيل الحماية");
            assertNotNull(exact(page, EnrollmentIdentity.TARGET));
            assertNotNull(exact(page, EnrollmentIdentity.SIGNER));
            assertNotNull(exact(page, "نسخ المكوّن وفتح Andoff"));
            exact(page, "إلغاء الموافقة المحلية").performClick();
            assertFalse(Enrollment.pending(app));
            assertNull(shadowOf(controller.get()).getNextStartedActivity());
            assertFalse(Enrollment.verifiedOwner(app));
            assertNoPolicyApplied();
        }
    }

    @Implements(DevicePolicyManager.class)
    public static class PrivateDns extends org.robolectric.shadows.ShadowDevicePolicyManager {
        static int mode;
        static volatile String requestedHost, selectedVpn;
        @Implementation protected String getAlwaysOnVpnPackage(ComponentName admin) { return selectedVpn; }
        static volatile int writes;
        @Implementation protected int getGlobalPrivateDnsMode(ComponentName admin) { return mode; }
        @Implementation protected int setGlobalPrivateDnsModeSpecifiedHost(ComponentName admin, String host) {
            requestedHost = host;
            writes++;
            // Simulate an OEM reporting success without actually applying the change.
            return DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR;
        }
    }

    @Test @Config(shadows = PrivateDns.class)
    public void onePaperConfirmationSetsHostDirectlyAndRequiresReadbackBeforeLocking() throws Exception {
        shadowOf(dpm).setDeviceOwner(target);
        PrivateDns.mode = DevicePolicyManager.PRIVATE_DNS_MODE_OFF;
        PrivateDns.writes = 0;
        PrivateDns.requestedHost = null;
        if (android.os.Build.VERSION.SDK_INT >= 33)
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity host = controller.get();
            wizard(host, "إنشاء رمز الحماية");
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog auth = ShadowAlertDialog.getLatestAlertDialog();
            try (var paper = new PinStrengthTest.Paper(auth, 1)) {
                paper.acknowledge();
                assertEquals(0, PrivateDns.writes);
                assertNoPolicyApplied();
                paper.confirmInArabic();
                long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
                while (auth.isShowing() && System.nanoTime()<deadline) {
                    Thread.sleep(30);
                    shadowOf(Looper.getMainLooper()).idle();
                }
                assertFalse(auth.isShowing());
                paper.assertErased();
            }
            assertTrue(new PinStore(app).readyForSetup());
            long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            while (MainActivity.operationInProgress() && System.nanoTime()<deadline) {
                Thread.sleep(30);
                shadowOf(Looper.getMainLooper()).idle();
            }
            assertFalse(MainActivity.operationInProgress());
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(shadowOf(host).getLastRequestedPermission());
            assertNull(shadowOf(host).peekNextStartedActivityForResult());
            assertNull(shadowOf(host).getNextStartedActivity());
            assertEquals(1, PrivateDns.writes);
            assertEquals(Policy.HOST, PrivateDns.requestedHost);
            assertEquals(DevicePolicyManager.PRIVATE_DNS_MODE_OFF, PrivateDns.mode);
            assertNotNull(exact(host.findViewById(android.R.id.content),
                    "لم يؤكّد أندرويد إعداد خادم الحجب. لم نفعّل القفل."));
            assertNull(exact(host.findViewById(android.R.id.content), "حجب المواقع مفعّل"));
            assertNoPolicyApplied();
        }
    }

    @Test @Config(shadows = PrivateDns.class, qualifiers = "iw")
    public void dnsOffNeverSendsOwnerToSettingsOrSkipsCode() throws Exception {
        shadowOf(dpm).setDeviceOwner(target);
        new PinStore(app).create(STRONG_PIN.toCharArray());
        PrivateDns.mode = DevicePolicyManager.PRIVATE_DNS_MODE_OFF;
        PrivateDns.writes = 0;
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity host = controller.get();
            View root = host.findViewById(android.R.id.content);
            assertNull(exact(root, "ضبط DNS الخاص"));
            assertNull(exact(root, "إعدادات الشبكة"));
            View consent = wizard(host, "تفعيل حجب المواقع");
            assertNotNull(exact(consent, "قبل تفعيل حجب المواقع"));
            assertNull(exact(consent, PinDialog.ACK));
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(shadowOf(host).getNextStartedActivity());
            AlertDialog auth = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(exact(auth.getWindow().getDecorView(), PinDialog.ACK));
            auth.cancel();
            assertEquals(0, PrivateDns.writes);
            assertEquals(DevicePolicyManager.PRIVATE_DNS_MODE_OFF, PrivateDns.mode);
            assertNoPolicyApplied();
        }
    }

    @Test @Config(sdk=36,shadows=PrivateDns.class)
    public void togetherShowsConsentBeforeOnePaperPromptAndCancelDoesNotChangeSettings() {
        shadowOf(dpm).setDeviceOwner(target);
        PrivateDns.mode=DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC;
        PrivateDns.writes=0;
        try(var controller=Robolectric.buildActivity(MainActivity.class).setup()) {
            var host=controller.get();
            View consent=wizard(host,"تفعيل الحماية معًا");
            assertNotNull(exact(consent,"الفحص الثلاثي"));
            assertNotNull(exact(consent,"تفعيل تنبيهات الشبكة"));
            assertNotNull(exact(consent,"فلتر الكلمات غير مفعّل (Chrome / Brave / Edge)"));
            assertNotNull(exact(consent,"قفل الإعدادات"));
            assertFalse(new PinStore(app).exists());
            assertNoPolicyApplied();
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog auth=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(exact(auth.getWindow().getDecorView(),"إخفاء الرمز والمتابعة"));
            auth.cancel();
            assertFalse(new PinStore(app).exists() || WatchService.requested(app));
            assertEquals(0,PrivateDns.writes);
            assertNoPolicyApplied();
        }
    }

    @Test @Config(shadows = PrivateDns.class)
    public void freshOwnerConsentCreatesCodeInSingleProtectedFlow() {
        shadowOf(dpm).setDeviceOwner(target);
        PrivateDns.mode = DevicePolicyManager.PRIVATE_DNS_MODE_OFF;
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View consent = wizard(controller.get(), "إنشاء رمز الحماية");
            assertNotNull(exact(consent,"قبل تفعيل حجب المواقع"));
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog auth = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(exact(auth.getWindow().getDecorView(), "إخفاء الرمز والمتابعة"));
            assertTrue((auth.getWindow().getAttributes().flags & android.view.WindowManager.LayoutParams.FLAG_SECURE)!=0);
            auth.cancel();
            assertFalse(new PinStore(app).exists());
            assertNull(shadowOf(controller.get()).getNextStartedActivity());
            assertNoPolicyApplied();
        }
    }

    @Test @Config(shadows = PrivateDns.class)
    public void verifiedOwnerStillRequiresPinAndSeparatePolicyConsent() throws Exception {
        PrivateDns.mode = DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC;
        prepare();
        shadowOf(dpm).setDeviceOwner(target);
        new AdminReceiver().onTransferOwnershipComplete(app, null);
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View page = wizard(controller.get(), "مراجعة إدارة الجهاز");
            assertNotNull(exact(page, "أكّد أندرويد أن سِتر مالك الجهاز"));
            assertNull(exact(page, "تثبيت DNS وحماية التطبيق"));
            View enable = exact(page, "تفعيل حجب المواقع");
            assertNotNull(enable);
            enable.performClick();
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog consent = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(consent.isShowing());
            assertNoPolicyApplied();
            assertNotNull(consent.getButton(AlertDialog.BUTTON_POSITIVE));
            consent.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog prompt = ShadowAlertDialog.getLatestAlertDialog();
            assertNotSame(consent, prompt);
            assertTrue(prompt.isShowing());
            View confirmation = exact(prompt.getWindow().getDecorView(), PinDialog.ACK);
            assertTrue(confirmation instanceof android.widget.CheckBox);
            assertFalse(((android.widget.CheckBox)confirmation).isChecked());
            prompt.cancel();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(Enrollment.verifiedOwner(app));
            assertNoPolicyApplied();
        }
    }

    private void assertNoPolicyApplied() {
        assertTrue(policy.getAll().isEmpty());
        UserManager users = app.getSystemService(UserManager.class);
        assertFalse(users.hasUserRestriction(UserManager.DISALLOW_CONFIG_PRIVATE_DNS));
        assertFalse(users.hasUserRestriction(UserManager.DISALLOW_CONFIG_VPN));
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService());
    }

    @SuppressWarnings("deprecation")
    @Test public void targetMetadataNamesOurProtectedTransferReceiver() throws Exception {
        assertEquals(target, ComponentName.unflattenFromString(EnrollmentIdentity.TARGET));
        ResolveInfo descriptor = new ResolveInfo();
        descriptor.activityInfo = app.getPackageManager().getReceiverInfo(target, PackageManager.GET_META_DATA);
        assertEquals(android.Manifest.permission.BIND_DEVICE_ADMIN, descriptor.activityInfo.permission);
        assertTrue(descriptor.activityInfo.exported);
        DeviceAdminInfo info = new DeviceAdminInfo(app, descriptor);
        assertEquals(target, info.getComponent());
        assertTrue(info.supportsTransferOwnership());
    }

    @Test public void matchingRequiresTheSpecificPackageAndOneCurrentSigner() {
        PackageInfo pkg = new PackageInfo();
        pkg.packageName = EnrollmentIdentity.SITR;
        String digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        Signature abc = new Signature(new byte[]{97, 98, 99});
        Signature other = new Signature(new byte[]{42});
        assertFalse(EnrollmentIdentity.matches(pkg, pkg.packageName, digest));
        pkg.signingInfo = new SigningInfo();
        shadowOf(pkg.signingInfo).setSignatures(new Signature[]{abc});
        assertTrue(EnrollmentIdentity.matches(pkg, pkg.packageName, digest));
        assertFalse(EnrollmentIdentity.matches(pkg, EnrollmentIdentity.ANDOFF, digest));
        assertFalse(EnrollmentIdentity.matches(pkg, pkg.packageName, EnrollmentIdentity.SIGNER));
        assertFalse(EnrollmentIdentity.matches(pkg, pkg.packageName, EnrollmentIdentity.ANDOFF_SIGNER));
        shadowOf(pkg.signingInfo).setSignatures(new Signature[]{abc, other});
        assertFalse(EnrollmentIdentity.matches(pkg, pkg.packageName, digest));
        shadowOf(pkg.signingInfo).setSignatures(new Signature[]{other});
        shadowOf(pkg.signingInfo).setPastSigningCertificates(new Signature[]{abc});
        assertFalse(EnrollmentIdentity.matches(pkg, pkg.packageName, digest));
    }

    @Test public void neitherOrdinaryAdminNorProfileOwnerCanConfirmTransfer() {
        assertEquals(NO_VISIBLE_OWNER, EnrollmentIdentity.manager(app));
        shadowOf(dpm).setActiveAdmin(target);
        assertEquals(NO_VISIBLE_OWNER, EnrollmentIdentity.manager(app));
        new AdminReceiver().onTransferOwnershipComplete(app, null);
        assertTrue(transition.getAll().isEmpty());
        shadowOf(dpm).setProfileOwner(target);
        assertEquals(PROFILE, EnrollmentIdentity.manager(app));
        Enrollment.completedSetup(app);
        new AdminReceiver().onTransferOwnershipComplete(app, null);
        assertEquals("", Enrollment.origin(app));
        assertTrue(transition.getAll().isEmpty());
        assertNoPolicyApplied();
    }

    @Test public void unknownOwnerAndMissingPinCannotStartAMigration() throws Exception {
        shadowOf(dpm).setDeviceOwner(new ComponentName("other.controller", "other.controller.Admin"));
        assertEquals(OTHER, EnrollmentIdentity.manager(app));
        shadowOf(dpm).setDeviceOwner(source);
        assertEquals(ANDOFF_UNKNOWN, EnrollmentIdentity.manager(app));
        Trust.andoff = true;
        assertEquals(ANDOFF_VERIFIED, EnrollmentIdentity.manager(app));
        assertThrows(IllegalStateException.class, () -> Enrollment.prepare(app));
        new PinStore(app).create(STRONG_PIN.toCharArray());
        Trust.andoff = false;
        assertThrows(IllegalStateException.class, () -> Enrollment.prepare(app));
        Trust.self = false;
        assertEquals(UNVERIFIED, EnrollmentIdentity.manager(app));
        assertFalse(Enrollment.pending(app));
        assertNoPolicyApplied();
    }

    @Test public void consentRequiresSameBootAndExpiresAtFifteenMinutes() throws Exception {
        prepare();
        ShadowSystemClock.advanceBy(14, TimeUnit.MINUTES);
        assertTrue(Enrollment.pending(app));
        ShadowSystemClock.advanceBy(1, TimeUnit.MINUTES);
        assertFalse(Enrollment.pending(app));
        Enrollment.prepare(app);
        assertTrue(Enrollment.pending(app));
        Settings.Global.putInt(app.getContentResolver(), Settings.Global.BOOT_COUNT, 5);
        assertFalse(Enrollment.pending(app));
        Enrollment.prepare(app);
        Enrollment.cancel(app);
        assertFalse(Enrollment.pending(app));
        assertNoPolicyApplied();
    }

    @Test public void transferRechecksOwnerAndConsumesOnlyLocalConsentOnce() throws Exception {
        prepare();
        Map<String, ?> previousPin = credentials.getAll();
        AdminReceiver receiver = new AdminReceiver();
        receiver.onTransferOwnershipComplete(app, null);
        assertTrue(Enrollment.pending(app));
        shadowOf(dpm).setDeviceOwner(target);
        Trust.self = false;
        receiver.onTransferOwnershipComplete(app, null);
        assertFalse(transition.contains("received"));
        Trust.self = true;
        assertEquals(SELF, EnrollmentIdentity.manager(app));
        receiver.onTransferOwnershipComplete(app, null);
        assertTrue(transition.getBoolean("received", false));
        assertTrue(transition.getBoolean("local_request", false));
        assertFalse(Enrollment.pending(app));
        receiver.onTransferOwnershipComplete(app, null);
        assertTrue(transition.getBoolean("local_request", false));
        Enrollment.reset(app);
        assertTrue(transition.getAll().isEmpty());
        assertTrue(Enrollment.verifiedOwner(app));
        assertEquals(previousPin, credentials.getAll());
        assertNoPolicyApplied();
    }

    @Test public void hostileTransferExtrasNeverBecomeConsentCredentialsOrPolicies() {
        shadowOf(dpm).setDeviceOwner(target);
        PersistableBundle input = new PersistableBundle();
        input.putBoolean("local_request", true);
        input.putBoolean("managed", true);
        input.putBoolean("setup", true);
        input.putString("hash", "fake");
        input.putString("source", EnrollmentIdentity.SOURCE);
        new AdminReceiver().onTransferOwnershipComplete(app, input);
        assertTrue(transition.getBoolean("received", false));
        assertFalse(transition.getBoolean("local_request", true));
        assertEquals(2, transition.getAll().size());
        assertTrue(credentials.getAll().isEmpty());
        assertNoPolicyApplied();
        new AdminReceiver().onDisabled(app, new Intent());
        assertTrue(transition.getBoolean("received", false));
        shadowOf(dpm).setDeviceOwner(source);
        assertFalse(Enrollment.verifiedOwner(app));
        assertEquals("", Enrollment.origin(app));
        new AdminReceiver().onDisabled(app, new Intent());
        assertTrue(transition.getAll().isEmpty());
    }
}
