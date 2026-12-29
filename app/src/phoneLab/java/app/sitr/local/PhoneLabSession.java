package app.sitr.local;

import android.content.Context;
import android.os.Build;

/** Keep the automated lab limited to disposable AVDs. */
final class PhoneLabSession extends PhoneActivationSession {
    static boolean emulator() {
        return Build.VERSION.SDK_INT >= 34 && Build.VERSION.SDK_INT <= 36
                && "ranchu".equals(Build.HARDWARE) && "userdebug".equals(Build.TYPE)
                && "sdk_phone64_x86_64".equals(Build.PRODUCT)
                && Build.FINGERPRINT.startsWith("Android/sdk_phone64_x86_64/emu64x:");
    }

    static boolean allowed(Context context) {
        return emulator() && eligible(context);
    }

    @Override boolean enroll(Context context) throws Exception {
        return emulator() && super.enroll(context);
    }
}
