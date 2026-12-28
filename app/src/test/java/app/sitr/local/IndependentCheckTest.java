package app.sitr.local;

import java.net.URL;
import java.util.Base64;
import javax.net.ssl.HttpsURLConnection;
import org.junit.Test;
import static org.junit.Assert.*;

public class IndependentCheckTest {
    @Test public void requestHasOneFixedHarmlessQuestion() throws Exception {
        URL u = IndependentCheck.endpoint();
        assertEquals("https",u.getProtocol());
        assertEquals("8.8.8.8",u.getHost());
        assertEquals("/dns-query",u.getPath());
        byte[] actual = Base64.getUrlDecoder().decode(u.getQuery().substring(4));
        byte[] expected = {0,0,1,0,0,1,0,0,0,0,0,0,10,'b','a','d','e','x','a','m','p','l','e',
                3,'c','o','m',0,0,1,0,1};
        assertArrayEquals(expected,actual);
        assertFalse(IndependentCheck.answered(null));
    }

    @Test public void controlOverHttpsAnswersDespiteSystemDenyWhenRequested() throws Exception {
        org.junit.Assume.assumeTrue("yes".equals(System.getenv("SITR_LIVE_CONTROL")));
        // The JDK may release the TLS connection as soon as request() closes the
        // response stream. Verify the endpoint's handshake on an open socket.
        HttpsURLConnection handshake = (HttpsURLConnection)IndependentCheck.endpoint().openConnection();
        try {
            handshake.setConnectTimeout(4000);
            handshake.setReadTimeout(4000);
            handshake.setInstanceFollowRedirects(false);
            handshake.connect();
            assertTrue(handshake.getCipherSuite().startsWith("TLS_"));
        } finally { handshake.disconnect(); }
        HttpsURLConnection conn = (HttpsURLConnection)IndependentCheck.endpoint().openConnection();
        try {
            assertTrue(IndependentCheck.request(conn));
            assertFalse(conn.getInstanceFollowRedirects());
        } finally { conn.disconnect(); }
    }
}
