package app.sitr.local;

import android.app.admin.DeviceAdminReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PersistableBundle;

/** The receiver declares eligibility only. Policy changes require approval inside Sitr. */
public final class AdminReceiver extends DeviceAdminReceiver {
    @Override public void onTransferOwnershipComplete(Context context, PersistableBundle ignored) {
        Enrollment.completedTransfer(context);
    }

    @Override public void onDisabled(Context context, Intent intent) {
        if (!new Policy(context).isOwner()) Enrollment.reset(context);
    }

    @Override public CharSequence onDisableRequested(Context context, Intent intent) {
        return I18n.t("بعد إلغاء تنشيط مسؤول الجهاز، يمكنك إزالة سِتر من الإعدادات. ")
                + I18n.t("إزالة التطبيق توقف فلتره المحلي.");
    }
}
