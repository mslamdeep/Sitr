package app.sitr.local;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** User-enabled network checking only. Never establishes or replaces a VPN. */
public final class WatchService extends Service implements RouteChecks.Listener {
    private static final String CHANNEL = "sitr.check";
    private static final String ALERT = "sitr.problem";
    private static final int NOTICE = 54, WARNING = 55;
    static volatile boolean running;
    private RouteChecks checks;
    private NotificationManager notifications;
    private boolean foreground;
    private int lastVerdict = NetworkProbe.UNKNOWN;
    private String lastWifi = "";

    static boolean requested(Context context) {
        return context.getSharedPreferences("checks",MODE_PRIVATE).getBoolean("watch",false);
    }

    private static void save(Context context,boolean value) {
        context.getSharedPreferences("checks",MODE_PRIVATE).edit().putBoolean("watch",value).apply();
    }

    static boolean notificationsAllowed(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null || !nm.areNotificationsEnabled()) return false;
        for (String id : new String[]{CHANNEL,ALERT}) {
            NotificationChannel channel = nm.getNotificationChannel(id);
            if (channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
        }
        return true;
    }

    static boolean resumeIfRequested(Context c) {
        if (!requested(c) || new Policy(c).isLegacyVpn() || !new PinStore(c).exists() || !notificationsAllowed(c)) return false;
        try {
            c.startForegroundService(new Intent(c,WatchService.class));
            return true;
        } catch (RuntimeException rejected) { return false; }
    }

    static boolean optIn(Context c) {
        if (!notificationsAllowed(c)) return false;
        save(c,true);
        if (resumeIfRequested(c)) return true;
        save(c,false);
        return false;
    }

    static void optOut(Context c) {
        save(c,false);
        c.stopService(new Intent(c,WatchService.class));
    }

    private Notification status(String title,String detail,boolean warn) {
        PendingIntent open = PendingIntent.getActivity(this,1,
                new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this,warn ? ALERT : CHANNEL)
                .setSmallIcon(R.drawable.ic_notice).setContentTitle(title).setContentText(detail)
                .setStyle(new Notification.BigTextStyle().bigText(detail)).setContentIntent(open)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true)
                .setOngoing(!warn).setAutoCancel(warn).setShowWhen(true).build();
    }

    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        if (!requested(this) || new Policy(this).isLegacyVpn() || !new PinStore(this).exists() || !notificationsAllowed(this)) {
            stopSelf(); return START_NOT_STICKY;
        }
        if (foreground) { checks.now(); return START_STICKY; }
        try {
            notifications = getSystemService(NotificationManager.class);
            notifications.createNotificationChannel(new NotificationChannel(
                    CHANNEL,I18n.t("فحص الشبكة"), NotificationManager.IMPORTANCE_LOW));
            notifications.createNotificationChannel(new NotificationChannel(
                    ALERT,I18n.t("تنبيهات الحجب"), NotificationManager.IMPORTANCE_DEFAULT));
            Notification initial = status(I18n.t("سِتر • فحص الشبكة"),I18n.t("نتحقق من الحجب على هذه الشبكة."),false);
            if (Build.VERSION.SDK_INT >= 34)
                startForeground(NOTICE, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(NOTICE,initial);
            foreground = true;
            checks = RouteChecks.of(this);
            running = true;
            checks.subscribe(this);
            return START_STICKY;
        } catch (RuntimeException unavailable) {
            stopSelf();
            return START_NOT_STICKY;
        }
    }

    @Override public void changed() {
        if (!foreground) return;
        if (!notificationsAllowed(this)) { stopSelf(); return; }
        SetupStatus.Reading state = new SetupStatus.Reading(this,new Policy(this),new PinStore(this),checks);
        RouteChecks.Route route = state.route;
        NetworkProbe.Result result = state.report;
        int verdict = state.protectedNow() ? NetworkProbe.PASS : state.bypass ||
                (result != null && result.verdict == NetworkProbe.FAIL) ? NetworkProbe.FAIL : NetworkProbe.UNKNOWN;
        String heading = checks.checking() ? I18n.t("جارٍ فحص الحجب") : RouteChecks.headline(verdict);
        String wifi = state.compatible ? "" : checks.wifiNotice(route,
                android.os.Build.VERSION.SDK_INT >= 30 && state.trusted && state.enforced);
        String label = state.localTunnel ? DnsVpnService.routeLabel() :
                state.compatible ? I18n.t("لم يتأكّد اتصال سِتر المحلي") : route.label();
        String detail = state.bypass ? I18n.t("قد تتجاوز بعض التطبيقات الحجب.") :
                result == null || (result.verdict == NetworkProbe.PASS && !state.protectedNow())
                    ? label : label + " • " + I18n.t(result.detail);
        if (!wifi.isEmpty()) detail += "\n" + wifi;
        if (checks.automaticLimited()) detail += I18n.t(" تعذّرت مراقبة بعض التغييرات.");
        try {
            notifications.notify(NOTICE,status(I18n.t("سِتر • ") + heading,detail,false));
            if (checks.checking()) return;
            if (!wifi.isEmpty() && !wifi.equals(lastWifi)) {
                notifications.notify(WARNING,status(I18n.t("سِتر • راجع اتصال واي فاي"),wifi,true));
            } else if (verdict == NetworkProbe.FAIL ||
                    (lastVerdict == NetworkProbe.PASS && verdict == NetworkProbe.UNKNOWN && route.network != null)) {
                notifications.notify(WARNING,status(I18n.t("آخر تنبيه • ") + heading,detail,true));
            } else if (wifi.isEmpty()) notifications.cancel(WARNING);
            lastWifi = wifi;
            lastVerdict = verdict;
        } catch (SecurityException denied) { stopSelf(); }
    }

    @Override public void onDestroy() {
        running = false;
        if (checks != null) checks.unsubscribe(this);
        if (notifications != null) notifications.cancel(WARNING);
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE);
        foreground = false;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
