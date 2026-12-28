package app.sitr.local;

import android.app.Application;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Looper;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowApplication;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,36})
public class MonitorTest {
    Application app;
    ShadowApplication events;
    SharedPreferences opt, pins;
    NotificationManager nm;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        events = shadowOf(app);
        opt = app.getSharedPreferences("checks",Context.MODE_PRIVATE);
        pins = app.getSharedPreferences("sitr_credentials",Context.MODE_PRIVATE);
        opt.edit().clear().commit();
        pins.edit().clear().commit();
        nm = app.getSystemService(NotificationManager.class);
        shadowOf(nm).setNotificationsEnabled(true);
        while (events.getNextStartedService() != null) { }
    }

    private void consent() {
        pins.edit().putString("salt","AAECAwQFBgcICQoLDA0ODxAREhMUFRYX")
                .putString("hash","yDBLRIztQe1K/t+fm9GXJQ/SUNXVyQXJBOtEjeOZIb8=").commit();
        opt.edit().putBoolean("watch",true).commit();
    }

    @Test public void noMonitoringWithoutOptInOrWithoutPermission() {
        WatchBoot receiver = new WatchBoot();
        receiver.onReceive(app,new Intent(Intent.ACTION_BOOT_COMPLETED));
        assertNull(events.getNextStartedService());
        opt.edit().putBoolean("watch",true).commit();
        receiver.onReceive(app,new Intent(Intent.ACTION_BOOT_COMPLETED));
        assertNull(events.getNextStartedService());
        consent();
        shadowOf(nm).setNotificationsEnabled(false);
        receiver.onReceive(app,new Intent(Intent.ACTION_BOOT_COMPLETED));
        assertNull(events.getNextStartedService());
    }

    @Test public void bootAndUpdateResumeOnlyUserSelectedMonitor() {
        consent();
        WatchBoot receiver = new WatchBoot();
        receiver.onReceive(app,new Intent(Intent.ACTION_AIRPLANE_MODE_CHANGED));
        assertNull(events.getNextStartedService());
        for (String action : new String[]{Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_MY_PACKAGE_REPLACED}) {
            receiver.onReceive(app,new Intent(action));
            Intent requested = events.getNextStartedService();
            assertNotNull(requested);
            assertEquals(WatchService.class.getName(),requested.getComponent().getClassName());
            assertNull(events.getNextStartedService());
        }
        WatchService.optOut(app);
        receiver.onReceive(app,new Intent(Intent.ACTION_BOOT_COMPLETED));
        assertNull(events.getNextStartedService());
    }

    @Test public void visibleMonitorStartsAndStopsCleanly() {
        consent();
        ServiceController<WatchService> service = Robolectric.buildService(WatchService.class)
                .create().startCommand(0,1);
        try {
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(WatchService.running);
            assertTrue(shadowOf(nm).getAllNotifications().size() > 0);
            assertNull(RouteChecks.of(app).current(RouteChecks.of(app).route()));
        } finally { service.destroy(); }
        assertFalse(WatchService.running);
    }
}
