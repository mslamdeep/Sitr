package app.sitr.local;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.provider.Settings;
import android.test.InstrumentationTestCase;
import android.test.InstrumentationTestRunner;
import java.util.Arrays;

/** Explicit one-shot check on a disposable emulator after both on-screen approvals. */
@SuppressWarnings("deprecation")
public final class PhoneOwnerTest extends InstrumentationTestCase {
    public void testNewOwnerLocks() throws Exception {
        InstrumentationTestRunner runner = (InstrumentationTestRunner) getInstrumentation();
        if (!"fresh-emulator".equals(runner.getArguments().getString("lab"))
                || !(getClass().getName() + "#testNewOwnerLocks").equals(
                        runner.getArguments().getString("class"))) return;
        Context app = runner.getTargetContext();
        PackageInfo target = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
        assertTrue(target.getLongVersionCode() == 1 && target.versionName.endsWith("-phone-lab"));
        assertTrue(PhoneLabSession.emulator());
        assertTrue(Enrollment.verifiedOwner(app));
        assertEquals(0, Settings.Global.getInt(app.getContentResolver(), "adb_wifi_enabled"));
        assertFalse(new PinStore(app).exists());
        String testPrefs = "phone_lab_pin_" + java.util.UUID.randomUUID();
        PinStore pin = new PinStore(new ContextWrapper(app) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return app.getSharedPreferences(testPrefs, MODE_PRIVATE);
            }
        });
        Policy policy = new Policy(app);
        assertFalse(pin.exists());
        assertFalse(policy.isManaged());
        assertFalse(policy.hasInheritedDnsRestriction());
        assertFalse(policy.dnsPlan().hasProvider());
        // Exercise the production verifier with a new random code. No UI credential is read.
        char[] paper = PinStore.generate();
        try {
            pin.create(paper);
            assertTrue(pin.readyForSetup());
            pin.verify(paper);
            mark("pin_verified");
            try {
                policy.enableDnsOnly(policy.dnsPlan(), false);
                assertTrue(policy.isDnsOnly() && policy.isDnsLocked() && policy.isEnforced());
                mark("dns_locked");
                assertTrue(policy.isUninstallProtected() && policy.isAppControlProtected());
                mark("app_locked");
                assertTrue(Enrollment.verifiedOwner(app));
            } finally {
                if (policy.isManaged()) {
                    pin.verify(paper);
                    policy.disable();
                }
                assertFalse(policy.isDnsLocked() || policy.isManaged() || policy.dnsPlan().hasProvider());
                mark("network_restored");
            }
        } finally {
            Arrays.fill(paper, '\0');
            app.deleteSharedPreferences(testPrefs);
            assertFalse(new PinStore(app).exists());
        }
    }

    private void mark(String name) {
        Bundle result = new Bundle();
        result.putBoolean(name, true);
        getInstrumentation().sendStatus(2, result);
    }
}
