package app.sitr.local;

import android.app.Service;
import android.net.ConnectivityManager;
import android.os.Looper;
import java.io.IOException;
import java.time.Duration;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Exercise the service scheduler without a device owner, live network, or real TUN. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={30,36},shadows={TunnelRecoveryTest.Platform.class,TunnelRecoveryTest.Engine.class},
        instrumentedPackages={"app.sitr.local.DnsVpnService","app.sitr.local.NativeTunnel"})
public class TunnelRecoveryTest {
    private DnsVpnService service;
    private static boolean eligible, registered, alive;
    private static int starts, faults;

    @Implements(className="app.sitr.local.DnsVpnService",isInAndroidSdk=false)
    public static class Platform extends org.robolectric.shadows.ShadowService {
        @Implementation protected boolean authorized() { return eligible; }
        @Implementation protected void establishTunnel() throws IOException {
            assertTrue(eligible);
            assertFalse("stale TUN must be released before starting",registered);
            registered=true;
            starts++;
            if (starts<=faults) throw new IOException();
            alive=true;
        }
    }
    @Implements(className="app.sitr.local.NativeTunnel",isInAndroidSdk=false)
    public static class Engine {
        @Implementation protected static boolean active() { return alive; }
        @Implementation protected static void release(DnsVpnService owner) { registered=alive=false; }
        @Implementation protected static void networkChanged() { }
    }

    @Before public void setup() {
        starts=faults=0;
        eligible=true;
        registered=alive=false;
        service=Robolectric.buildService(DnsVpnService.class).create().get();
        shadowOf(service.getSystemService(ConnectivityManager.class)).clearAllNetworks();
    }
    @After public void destroy() { service.onDestroy(); }
    private void advance(int seconds) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds));
    }

    @Test public void unexpectedNativeExitUsesNewDescriptorAndDoesNotClaimLiveFiltering() {
        assertEquals(Service.START_STICKY,service.onStartCommand(null,0,1));
        assertTrue(alive);
        alive=false;
        advance(15);
        assertTrue(alive);
        assertEquals(2,starts);
        assertEquals(FamilyTransport.UNAVAILABLE,DnsVpnService.transport());
        service.onStartCommand(null,0,2);
        assertEquals(2,starts);
    }

    @Test public void failureStopsTrafficUntilLockdownCanBeVerifiedAgain() {
        service.onStartCommand(null,0,1);
        eligible=false;
        advance(15);
        assertFalse(alive);
        assertFalse(registered);
        advance(1);
        assertEquals(1,starts);
        eligible=true;
        advance(2);
        assertTrue(alive);
        assertEquals(2,starts);
    }

    @Test public void revocationCancelsScheduledRecovery() {
        faults=3;
        service.onStartCommand(null,0,1);
        advance(1);
        assertEquals(2,starts);
        assertFalse(alive);
        service.onRevoke();
        advance(60);
        assertFalse(registered);
        assertEquals(2,starts);
        assertEquals(Service.START_NOT_STICKY,service.onStartCommand(null,0,2));
    }

    @Test public void failureBacksOffAndRecoversWithoutManualRestart() {
        faults=2;
        service.onStartCommand(null,0,1);
        advance(2);
        assertEquals(2,starts);
        assertFalse(alive);
        advance(1);
        assertEquals(3,starts);
        assertTrue(alive);
    }
}
