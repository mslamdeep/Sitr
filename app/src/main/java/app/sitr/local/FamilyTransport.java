package app.sitr.local;

import android.net.Network;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Reachability of a verified family endpoint on one Android Network.
 * This is not evidence that Android or any other app is actually using that path.
 */
public enum FamilyTransport {
    DOT, DOH, UNAVAILABLE;

    /** Worker only. The two transports have separate budgets so a dropped 853 cannot starve 443. */
    public static FamilyTransport probe(Network network) {
        if (network == null || Thread.currentThread().isInterrupted()) return UNAVAILABLE;
        try (FilterResolver client = FilterResolver.onNetwork(network, DOT)) {
            return client.probeTransport();
        } catch (RuntimeException unavailable) {
            return UNAVAILABLE;
        }
    }

    interface Exchange {
        byte[] ask(byte[] query) throws IOException;
    }

    /** Never combine partial results from distinct providers, endpoints, routes or transports. */
    static boolean verified(Exchange session) throws IOException {
        NetworkProbe.Test[] tests = NetworkProbe.Test.values();
        NetworkProbe.Answer[] answers = new NetworkProbe.Answer[tests.length];
        for (NetworkProbe.Test test : tests) {
            if (Thread.currentThread().isInterrupted()) return false;
            byte[] query = question(test);
            byte[] result = session.ask(query);
            if (result == null || !DnsPacket.matches(query, result)) return false;
            answers[test.ordinal()] = NetworkProbe.parse(test, result, result[3] & 15);
            if (answers[test.ordinal()] == NetworkProbe.Answer.ERROR) return false;
        }
        return NetworkProbe.classify(answers, true).verdict == NetworkProbe.PASS;
    }

    static byte[] question(NetworkProbe.Test test) throws IOException {
        return question(test.host, test.type, 0x5300 + test.ordinal());
    }

    static byte[] question(String host, int type, int id) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(48);
        DataOutputStream dns = new DataOutputStream(bytes);
        dns.writeShort(id);
        dns.writeShort(0x0100); // Standard recursive question.
        dns.writeShort(1);
        dns.write(new byte[6]);
        for (String label : host.split("\\.")) {
            dns.writeByte(label.length());
            dns.writeBytes(label);
        }
        dns.writeByte(0);
        dns.writeShort(type);
        dns.writeShort(1);
        return bytes.toByteArray();
    }
}
