package app.sitr.local;

import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;

/** Physical networks only. Observing them never requests a radio or enables mobile data. */
final class FamilyRoute {
    private FamilyRoute() {}

    static NetworkRequest request(boolean wifiOnly) {
        NetworkRequest.Builder request = new NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN);
        if (wifiOnly) request.addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
        return request.build();
    }

    static boolean usable(NetworkCapabilities c) {
        return c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                && !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
                && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED);
    }

    static RouteChecks.Route snapshot(ConnectivityManager cm, Network n) {
        if (cm == null || n == null) return null;
        NetworkCapabilities c = cm.getNetworkCapabilities(n);
        if (!usable(c)) return null;
        return new RouteChecks.Route(n, c, cm.getLinkProperties(n));
    }

    // Prefer a validated Wi-Fi link. During strict DNS validation the only
    // available Wi-Fi may lack VALIDATED; probe its encrypted transports anyway.
    static RouteChecks.Route find(ConnectivityManager cm, boolean wifiOnly) {
        return find(cm,wifiOnly,java.util.Collections.emptySet());
    }

    @SuppressWarnings("deprecation")
    static RouteChecks.Route find(ConnectivityManager cm, boolean wifiOnly, java.util.Set<Network> blocked) {
        RouteChecks.Route best = null;
        int score = -1;
        for (Network n : cm.getAllNetworks()) {
            if (blocked.contains(n)) continue;
            RouteChecks.Route candidate = snapshot(cm, n);
            if (candidate == null || (wifiOnly && !candidate.wifi)) continue;
            int priority = (candidate.validated ? 4 : 0) + (candidate.wifi ? 2 : candidate.mobile ? 0 : 1);
            if (priority > score) {
                best = candidate;
                score = priority;
            }
        }
        return best;
    }

    @SuppressWarnings("deprecation")
    static boolean hasVpn(ConnectivityManager cm) {
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
        }
        return false;
    }
}
