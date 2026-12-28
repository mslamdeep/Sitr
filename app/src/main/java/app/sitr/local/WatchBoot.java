package app.sitr.local;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Resume opt-in checks only. Never change network settings from a receiver. */
public final class WatchBoot extends BroadcastReceiver {
    @Override public void onReceive(Context context,Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {
            WatchService.resumeIfRequested(context);
        }
    }
}
