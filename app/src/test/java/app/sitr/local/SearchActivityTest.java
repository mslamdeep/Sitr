package app.sitr.local;

import android.app.AlertDialog;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowAlertDialog;
import java.util.Base64;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,36}, shadows=SearchActivityTest.Signer.class,
        instrumentedPackages="app.sitr.local.EnrollmentIdentity")
public class SearchActivityTest {
    @Implements(className="app.sitr.local.EnrollmentIdentity", isInAndroidSdk=false)
    public static class Signer {
        @Implementation protected static boolean trustedSelf(Context c) { return true; }
    }

    private final Context app=RuntimeEnvironment.getApplication();

    @Test public void incompleteSetupOpensOnlyTheMainScreen() {
        try (var controller=Robolectric.buildActivity(SearchActivity.class).create()) {
            SearchActivity host=controller.get();
            assertTrue(host.isFinishing());
            Intent target=shadowOf(host).getNextStartedActivity();
            assertEquals(new ComponentName(app,MainActivity.class),target.getComponent());
            assertNull(target.getData());
            assertNull(shadowOf(host).getNextStartedActivity());
        }
    }

    @Test public void shortcutIgnoresInputAndClosesOnCancel() {
        shadowOf(app.getSystemService(DevicePolicyManager.class))
                .setDeviceOwner(new ComponentName(app,AdminReceiver.class));
        app.getSharedPreferences("sitr_credentials",Context.MODE_PRIVATE).edit()
                .putInt("strength",3)
                .putString("salt",Base64.getEncoder().encodeToString(new byte[24]))
                .putString("hash",Base64.getEncoder().encodeToString(new byte[32])).apply();
        app.getSharedPreferences("sitr_search_policy",Context.MODE_PRIVATE).edit()
                .putBoolean("confirmed",true).apply();
        Intent shortcut=new Intent(app,SearchActivity.class).setAction(Intent.ACTION_MAIN)
                .putExtra(Intent.EXTRA_TEXT,"example").putExtra("query","example");
        try (var controller=Robolectric.buildActivity(SearchActivity.class,shortcut).setup()) {
            SearchActivity host=controller.get();
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertTrue(dialog.isShowing());
            assertNull(shadowOf(host).getNextStartedActivity());
            dialog.cancel();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(host.isFinishing());
        }
    }
}
