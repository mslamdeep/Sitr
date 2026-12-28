package app.sitr.local;

import android.net.Network;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Base64;
import javax.net.ssl.HttpsURLConnection;

/**
 * A single consented negative control. Never accepts a user-provided hostname or URL.
 * No VPN protection/exclusion, DNS settings change, HTTP redirect or returned address use.
 */
final class IndependentCheck {
    private IndependentCheck() {}
    private static final byte[] CANARY = {
        0,0, 1,0, 0,1, 0,0, 0,0, 0,0,
        10,'b','a','d','e','x','a','m','p','l','e',3,'c','o','m',0,0,1,0,1
    };

    static boolean answered(Network network) {
        if (network == null) return false;
        HttpsURLConnection conn = null;
        try {
            // A numerical endpoint models a browser/app with a bundled resolver address.
            // Android still validates the HTTPS certificate, including the IP subjectAltName.
            URL endpoint = endpoint();
            conn = (HttpsURLConnection) network.openConnection(endpoint);
            return request(conn);
        } catch (IOException | RuntimeException failed) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    static URL endpoint() throws IOException {
        return new URL("https://8.8.8.8/dns-query?dns=" +
                Base64.getUrlEncoder().withoutPadding().encodeToString(CANARY));
    }

    static boolean request(HttpsURLConnection conn) throws IOException {
        if (!endpoint().toExternalForm().equals(conn.getURL().toExternalForm())) return false;
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(4000);
        conn.setReadTimeout(4000);
        conn.setUseCaches(false);
        conn.setRequestProperty("Accept","application/dns-message");
        if (conn.getResponseCode() != 200 || !"application/dns-message".equalsIgnoreCase(
                conn.getContentType()) || conn.getContentLengthLong() > 4096) return false;
        try (InputStream in = conn.getInputStream()) {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            byte[] buf = new byte[512];
            long stop = System.nanoTime() + 4_000_000_000L;
            for (int n; (n = in.read(buf)) != -1;) {
                if (n == 0 || body.size()+n > 4096 || System.nanoTime() > stop) return false;
                body.write(buf,0,n);
            }
            byte[] wire = body.toByteArray();
            return DnsPacket.matches(CANARY,wire)
                    && NetworkProbe.parse(NetworkProbe.Test.BLOCK4,wire,0) == NetworkProbe.Answer.ADDRESS;
        }
    }
}
