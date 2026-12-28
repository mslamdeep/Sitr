package app.sitr.local;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

/** Optional live checks send only DNS questions to the filtering provider. */
public class ResolverTest {
    @Test public void udpTunnelPackets() throws Exception {
        DnsPacketTest.main(new String[0]);
    }

    private static byte[] query(String host, int type) throws Exception {
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(payload);
        out.writeShort(0x4312);
        out.writeShort(0x0100);
        out.writeShort(1);
        out.write(new byte[6]);
        for (String label : host.split("\\.")) {
            out.writeByte(label.length());
            out.write(label.getBytes(StandardCharsets.US_ASCII));
        }
        out.writeByte(0);
        out.writeShort(type);
        out.writeShort(1);
        return payload.toByteArray();
    }

    private static byte[] resolve(FilterResolver client, String host, int type) throws Exception {
        byte[] question = query(host, type), result = client.resolve(question);
        assertTrue(DnsPacket.matches(question,result));
        return result;
    }

    @Test public void liveFilterIfRequested() throws Exception {
        String cases = System.getenv("SITR_FILTER_TEST_DOMAINS");
        org.junit.Assume.assumeTrue(cases != null && !cases.trim().isEmpty());
        try (FilterResolver client = new FilterResolver(socket -> true)) {
            for (String site : cases.split(",")) {
                byte[] response = resolve(client,site.trim(),1);
                assertTrue("Expected a filtered name", (response[3] & 15) == 3
                        || ((response[3] & 15) == 0 && response[6] == 0 && response[7] == 0));
            }
            NetworkProbe.Answer[] answers = new NetworkProbe.Answer[NetworkProbe.Test.values().length];
            for (NetworkProbe.Test q : NetworkProbe.Test.values()) {
                byte[] response = resolve(client, q.host, q.type);
                answers[q.ordinal()] = NetworkProbe.parse(q, response, response[3] & 15);
            }
            NetworkProbe.Result result = NetworkProbe.classify(answers, true);
            assertEquals(result.detail, NetworkProbe.PASS, result.verdict);
        }
    }
}
