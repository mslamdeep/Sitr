package app.sitr.local;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.provider.Settings;

/** Local consent history is never an authority. Only live Android state can establish ownership. */
final class Enrollment {
    private Enrollment() {}
    private static final String PREF = "owner_transition";
    private static final long WINDOW = 15 * 60_000L;
    private static SharedPreferences state(Context c) { return c.getSharedPreferences(PREF,Context.MODE_PRIVATE); }
    private static int boot(Context c) {
        return Settings.Global.getInt(c.getContentResolver(),Settings.Global.BOOT_COUNT,-1);
    }

    static void prepare(Context c) {
        if (!new PinStore(c).exists() || EnrollmentIdentity.manager(c) != EnrollmentIdentity.Manager.ANDOFF_VERIFIED)
            throw new IllegalStateException(I18n.t("تعذّر تأكيد طلب النقل. تأكّد من وجود رمز حماية ثم اختر «إعادة فحص الملكية»."));
        if (!state(c).edit().clear().putInt("boot",boot(c))
                .putLong("requested",SystemClock.elapsedRealtime()).commit())
            throw new IllegalStateException(I18n.t("تعذّر حفظ موافقتك على هذا الجهاز. أعد المحاولة."));
    }

    static boolean pending(Context c) {
        long start = state(c).getLong("requested",-1);
        long elapsed = SystemClock.elapsedRealtime() - start;
        int count = boot(c);
        return start >= 0 && elapsed >= 0 && elapsed < WINDOW && count >= 0 &&
                state(c).getInt("boot",-2) == count;
    }

    static void cancel(Context c) { state(c).edit().remove("requested").remove("boot").apply(); }

    static void completedTransfer(Context c) {
        // The platform callback doesn't authenticate a predecessor or supply a cancellable request.
        // Never import policy decisions, package names or credentials from its arbitrary extras.
        if (!verifiedOwner(c)) return;
        SharedPreferences pref = state(c);
        if (pref.getBoolean("received",false)) return;
        pref.edit().clear().putBoolean("received",true)
                .putBoolean("local_request",pending(c)).apply();
    }

    static void completedSetup(Context c) {
        if (verifiedOwner(c)) state(c).edit().clear().putBoolean("setup",true).apply();
    }

    static boolean verifiedOwner(Context c) {
        return new Policy(c).isOwner() && EnrollmentIdentity.trustedSelf(c);
    }

    static String origin(Context c) {
        if (!verifiedOwner(c)) return "";
        SharedPreferences pref = state(c);
        if (pref.getBoolean("received",false)) return pref.getBoolean("local_request",false) ?
                I18n.t("تلقّى سِتر إشعار نقل الإدارة خلال مهلة موافقتك.") :
                I18n.t("أكّد أندرويد نقل الإدارة، لكن تعذّر ربط النقل بطلب سابق على هذا الجهاز. راجع القيود قبل تعديلها.");
        if (pref.getBoolean("setup",false)) return I18n.t("سُجّل سِتر مديرًا للجهاز أثناء الإعداد الأولي.");
        if (SetupStatus.viaAssistant(c)) return I18n.t("تحقّق مساعد سِتر على ويندوز من ملكية الجهاز.");
        return I18n.t("الإدارة مؤكّدة. افحص الحماية داخل سِتر للتأكّد من عمل الحجب.");
    }

    static void reset(Context c) { state(c).edit().clear().apply(); }
}
