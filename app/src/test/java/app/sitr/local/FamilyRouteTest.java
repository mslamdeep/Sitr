package app.sitr.local;

import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowConnectivityManager;
import org.robolectric.shadows.ShadowNetwork;
import org.robolectric.shadows.ShadowNetworkCapabilities;
import org.robolectric.shadows.ShadowNetworkInfo;

import static android.net.NetworkCapabilities.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {30, 36})
@SuppressWarnings("deprecation")
public class FamilyRouteTest {
    private ConnectivityManager cm;
    private ShadowConnectivityManager networks;

    @Before public void setup() {
        cm = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager.class);
        networks = Shadow.extract(cm);
        networks.clearAllNetworks();
    }

    private static NetworkCapabilities physical(int transport, boolean validated) {
        NetworkCapabilities caps = ShadowNetworkCapabilities.newInstance();
        ShadowNetworkCapabilities state = Shadow.extract(caps);
        state.addTransportType(transport);
        state.addCapability(NET_CAPABILITY_INTERNET);
        state.addCapability(NET_CAPABILITY_NOT_VPN);
        state.addCapability(NET_CAPABILITY_NOT_SUSPENDED);
        if (validated) state.addCapability(NET_CAPABILITY_VALIDATED);
        return caps;
    }

    private Network connect(int type, NetworkCapabilities caps, boolean makeDefault) {
        NetworkInfo info = ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED, type, 0, true, true);
        Network network = ShadowNetwork.newInstance(type);
        networks.addNetwork(network, info);
        if (makeDefault) networks.setActiveNetworkInfo(info);
        networks.setNetworkCapabilities(network, caps);
        networks.setLinkProperties(network, new LinkProperties());
        return network;
    }

    @Test public void wifiProbeCannotBorrowValidationFromDefaultCellular() {
        Network mobile = connect(ConnectivityManager.TYPE_MOBILE,
                physical(TRANSPORT_CELLULAR, true), true);
        assertNull(FamilyRoute.find(cm, true));
        Network wifi = connect(ConnectivityManager.TYPE_WIFI, physical(TRANSPORT_WIFI, false), false);
        assertEquals(mobile, cm.getActiveNetwork());
        RouteChecks.Route probe = FamilyRoute.find(cm, true);
        assertEquals(wifi, probe.network);
        assertTrue(probe.wifi);
        assertFalse(probe.mobile);
        assertFalse(probe.validated);
        assertTrue(probe.sameLinks(cm.getLinkProperties(wifi)));
        RouteChecks.Route best = FamilyRoute.find(cm, false);
        assertEquals(mobile, best.network);
        assertTrue(best.mobile);
        assertTrue(best.validated);

        networks.setNetworkCapabilities(wifi, physical(TRANSPORT_WIFI, true));
        assertTrue(FamilyRoute.snapshot(cm, wifi).validated);
        assertEquals(wifi, FamilyRoute.find(cm, false).network);
        assertEquals(mobile, cm.getActiveNetwork());
    }

    @Test public void vpnAdvertisingWifiIsDetectedButNeverChosenAsAnUpstream() {
        Network wifi = connect(ConnectivityManager.TYPE_WIFI, physical(TRANSPORT_WIFI, true), true);
        assertFalse(FamilyRoute.hasVpn(cm));
        NetworkCapabilities vpn = physical(TRANSPORT_WIFI, true);
        ShadowNetworkCapabilities state = Shadow.extract(vpn);
        state.addTransportType(TRANSPORT_VPN);
        Network split = connect(ConnectivityManager.TYPE_VPN, vpn, false);
        assertTrue(FamilyRoute.hasVpn(cm));
        assertFalse(FamilyRoute.usable(vpn));
        assertNull(FamilyRoute.snapshot(cm, split));
        assertEquals(wifi, FamilyRoute.find(cm, false).network);
        networks.removeNetwork(wifi);
        assertNull(FamilyRoute.find(cm, false));
        assertNull(FamilyRoute.find(cm, true));
        networks.removeNetwork(split);
        assertFalse(FamilyRoute.hasVpn(cm));
    }

    @Test public void blockedNetworkNeverWinsSelection() {
        Network wifi = connect(ConnectivityManager.TYPE_WIFI, physical(TRANSPORT_WIFI,true),true);
        Network cell = connect(ConnectivityManager.TYPE_MOBILE,physical(TRANSPORT_CELLULAR,true),false);
        assertEquals(cell, FamilyRoute.find(cm,false,java.util.Set.of(wifi)).network);
        assertNull(FamilyRoute.find(cm,true,java.util.Set.of(wifi)));
        assertNull(FamilyRoute.find(cm,false,java.util.Set.of(cell,wifi)));
        assertEquals(wifi,FamilyRoute.find(cm,false).network);
    }

    @Test public void availabilityOnWifiDoesNotClaimThePhoneIsUsingIt() {
        String message = WifiCompatibility.describe(FamilyTransport.DOH,false,true,true);
        assertTrue(message.contains("بيانات الهاتف") && message.contains("443") && message.contains("853"));
        assertTrue(message.contains("فعّل"));
        assertFalse(WifiCompatibility.describe(FamilyTransport.DOH,false,false,false).contains("فعّل"));
        assertFalse(WifiCompatibility.describe(FamilyTransport.UNAVAILABLE,false,false,true).contains("نجح"));
        assertTrue(WifiCompatibility.describe(FamilyTransport.DOT,true,false,true).isEmpty());
    }

    @Test public void aPartialTunnelCannotPassAsDeviceProtection() throws Exception {
        LinkProperties links=new LinkProperties();
        links.setInterfaceName("tun0");
        // Android exposes RouteInfo for inspection only. Construct real framework
        // routes in the Robolectric sandbox to exercise both address families.
        var route = android.net.RouteInfo.class.getConstructor(android.net.IpPrefix.class,
                java.net.InetAddress.class, String.class);
        assertFalse(DnsVpnService.fullRoutes(null));
        assertFalse(DnsVpnService.fullRoutes(links));
        var v4 = java.net.InetAddress.getByName("0.0.0.0");
        var v6 = java.net.InetAddress.getByName("::");
        links.addRoute(route.newInstance(new android.net.IpPrefix(v4,0),v4,"tun0"));
        assertFalse(DnsVpnService.fullRoutes(links));
        links.addRoute(route.newInstance(new android.net.IpPrefix(v6,0),v6,"tun0"));
        assertTrue(DnsVpnService.fullRoutes(links));
    }

    @Test public void captiveSuspendedOrIncompleteWifiCannotBecomeAProbeCandidate() {
        Network wifi = connect(ConnectivityManager.TYPE_WIFI, physical(TRANSPORT_WIFI, true), true);
        NetworkCapabilities captive = physical(TRANSPORT_WIFI, true);
        ShadowNetworkCapabilities portal = Shadow.extract(captive);
        portal.addCapability(NET_CAPABILITY_CAPTIVE_PORTAL);
        reject(wifi, captive);
        for (int required : new int[]{NET_CAPABILITY_NOT_SUSPENDED,
                NET_CAPABILITY_INTERNET, NET_CAPABILITY_NOT_VPN}) {
            NetworkCapabilities caps = physical(TRANSPORT_WIFI, true);
            ShadowNetworkCapabilities state = Shadow.extract(caps);
            state.removeCapability(required);
            reject(wifi, caps);
        }
        assertFalse(FamilyRoute.usable(null));
        assertNull(FamilyRoute.snapshot(cm, null));
        assertNull(FamilyRoute.snapshot(null, wifi));
        assertNull(FamilyRoute.snapshot(cm, ShadowNetwork.newInstance(789)));
    }

    private void reject(Network wifi, NetworkCapabilities caps) {
        networks.setNetworkCapabilities(wifi, caps);
        assertFalse(FamilyRoute.usable(caps));
        assertNull(FamilyRoute.snapshot(cm, wifi));
        assertNull(FamilyRoute.find(cm, true));
        assertNull(FamilyRoute.find(cm, false));
    }
}
