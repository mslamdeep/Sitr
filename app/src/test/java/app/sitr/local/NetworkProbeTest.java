package app.sitr.local;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;

import org.junit.Test;

import static app.sitr.local.NetworkProbe.Answer.*;
import static app.sitr.local.NetworkProbe.*;
import static org.junit.Assert.*;

/** Synthetic DNS packets only. No sockets, phone APIs or external lookups. */
public class NetworkProbeTest {
    private static final byte[] GOOGLE = {(byte)216, (byte)239, 38, 120};
    private static final byte[] GOOGLE6 = {32, 1, 72, 96, 72, 2, 0, 50, 0, 0, 0, 0, 0, 0, 0, 120};
    private static final byte[] YOUTUBE4 = {(byte)216, (byte)239, 38, 119};
    private static final byte[] YOUTUBE6 = {32, 1, 72, 96, 72, 2, 0, 50, 0, 0, 0, 0, 0, 0, 0, 119};
    private static final byte[] ORDINARY = {(byte)142, (byte)251, (byte)155, 4};
    private static final byte[] ORDINARY6 = {32, 1, 72, 96, 7, 5, 0, 0, 0, 0, 0, 0, 0, 0, 0, 7};

    private static void name(DataOutputStream out, String host) throws IOException {
        for (String label : host.split("\\.")) {
            out.writeByte(label.length());
            out.writeBytes(label);
        }
        out.writeByte(0);
    }

    private static byte[] response(NetworkProbe.Test q, int code, byte[]... values) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeShort(7234);
        out.writeShort(0x8180 | code);
        out.writeShort(1);
        out.writeShort(values.length);
        out.writeInt(0);
        name(out, q.host);
        out.writeShort(q.type);
        out.writeShort(1);
        for (byte[] address : values) {
            out.writeShort(0xc00c);
            out.writeShort(q.type);
            out.writeShort(1);
            out.writeInt(60);
            out.writeShort(address.length);
            out.write(address);
        }
        return bytes.toByteArray();
    }

    private static Answer[] healthy() throws IOException {
        Answer[] answers = new Answer[NetworkProbe.Test.values().length];
        for (NetworkProbe.Test q : NetworkProbe.Test.values()) {
            boolean blocked = q == NetworkProbe.Test.BLOCK4 || q == NetworkProbe.Test.BLOCK6;
            byte[] ip = switch (q) {
                case GOOGLE4 -> GOOGLE;
                case GOOGLE6 -> GOOGLE6;
                case YOUTUBE -> YOUTUBE4;
                case YOUTUBE6 -> YOUTUBE6;
                default -> q.type == 1 ? ORDINARY : ORDINARY6;
            };
            byte[] wire = blocked ? response(q, 3) : response(q, 0, ip);
            answers[q.ordinal()] = parse(q, wire, blocked ? 3 : 0);
        }
        return answers;
    }

    @Test public void positiveAndNegativeControlsAndStrictMapping() throws Exception {
        Answer[] answers = healthy();
        assertEquals(PASS, classify(answers, true).verdict);
        for (NetworkProbe.Test q : NetworkProbe.Test.values()) {
            Answer[] partial = answers.clone();
            partial[q.ordinal()] = ERROR;
            assertEquals(UNKNOWN, classify(partial, true).verdict);
        }
    }

    @Test public void staleOrOfflineNeverPasses() throws Exception {
        assertEquals(UNKNOWN, classify(healthy(), false).verdict);
        assertEquals(UNKNOWN, classify(null, true).verdict);
        Answer[] allBlocked = healthy();
        Arrays.fill(allBlocked, ABSENT);
        assertEquals(UNKNOWN, classify(allBlocked, true).verdict);
        Answer[] interrupted = healthy();
        interrupted[NetworkProbe.Test.BLOCK6.ordinal()] = EMPTY;
        assertEquals(UNKNOWN, classify(interrupted, true).verdict);
    }

    @Test public void bypassWinsOverApparentProviderName() throws Exception {
        // Provider labels on a VPN are intentionally not inputs to classification.
        for (NetworkProbe.Test q : new NetworkProbe.Test[]{
                NetworkProbe.Test.BLOCK4, NetworkProbe.Test.BLOCK6}) {
            Answer[] observed = healthy();
            observed[q.ordinal()] = parse(q, response(q, 0, q.type == 1 ? ORDINARY : ORDINARY6), 0);
            assertEquals(FAIL, classify(observed, true).verdict);
            assertEquals(UNKNOWN, classify(observed, false).verdict);
            observed[NetworkProbe.Test.CONTROL6.ordinal()] = ERROR;
            assertEquals(FAIL, classify(observed, true).verdict);
        }
    }

    @Test public void searchAndYoutubeMismatchesAreDistinct() throws Exception {
        Answer[] answers = healthy();
        answers[NetworkProbe.Test.GOOGLE6.ordinal()] = ADDRESS;
        Result search = classify(answers, true);
        assertEquals(FAIL, search.verdict);
        assertTrue(search.detail.contains("Google"));
        NetworkProbe.Test yt = NetworkProbe.Test.YOUTUBE;
        answers = healthy();
        assertEquals(MODERATE, answers[yt.ordinal()]);
        answers[yt.ordinal()] = parse(yt, response(yt, 0, ORDINARY), 0);
        Result restricted = classify(answers, true);
        assertEquals(FAIL, restricted.verdict);
        assertTrue(restricted.detail.contains("يوتيوب"));
        assertEquals(MIXED, parse(yt, response(yt, 0, GOOGLE, ORDINARY), 0));
        NetworkProbe.Test yt6 = NetworkProbe.Test.YOUTUBE6;
        answers = healthy();
        answers[yt6.ordinal()] = parse(yt6, response(yt6, 0, GOOGLE6), 0);
        assertEquals(FAIL, classify(answers, true).verdict);
        answers[yt6.ordinal()] = EMPTY;
        assertEquals(UNKNOWN, classify(answers, true).verdict);
    }

    @Test public void familyRequiresModerateMappingOnBothAddressFamilies() throws Exception {
        NetworkProbe.Test yt = NetworkProbe.Test.YOUTUBE, yt6 = NetworkProbe.Test.YOUTUBE6;
        Answer[] previous = healthy();
        previous[yt.ordinal()] = parse(yt, response(yt, 0, ORDINARY), 0);
        previous[yt6.ordinal()] = parse(yt6, response(yt6, 0, ORDINARY6), 0);
        assertEquals(FAIL, classify(previous, true).verdict);
        for (NetworkProbe.Test q : new NetworkProbe.Test[]{yt, yt6}) {
            Answer[] answers = healthy();
            assertEquals(MODERATE, answers[q.ordinal()]);
            byte[] ordinary = q == yt ? ORDINARY : ORDINARY6;
            byte[] moderate = q == yt ? YOUTUBE4 : YOUTUBE6;
            answers[q.ordinal()] = parse(q, response(q, 0, ordinary), 0);
            assertEquals(FAIL, classify(answers, true).verdict);
            answers[q.ordinal()] = parse(q, response(q, 0, moderate, ordinary), 0);
            assertEquals(MIXED, answers[q.ordinal()]);
            assertEquals(FAIL, classify(answers, true).verdict);
        }
    }

    @Test public void noTimeoutTruncationOrSinkholeCountsAsBlocked() throws Exception {
        NetworkProbe.Test q = NetworkProbe.Test.BLOCK4;
        assertEquals(ERROR, parse(q, null, 3));
        assertEquals(ERROR, parse(q, response(q, 2), 2));
        assertEquals(ERROR, parse(q, response(q, 3), 0));
        assertEquals(ERROR, parse(q, response(q, 0, new byte[4]), 0));
        assertEquals(ERROR, parse(q, response(NetworkProbe.Test.CONTROL4, 3), 3));
        assertEquals(ERROR, parse(q, response(q, 3, ORDINARY), 3));
        byte[] truncated = response(q, 3);
        truncated[2] |= 2;
        assertEquals(ERROR, parse(q, truncated, 3));
        byte[] missingAuthority = response(q, 3);
        missingAuthority[9] = 1;
        assertEquals(ERROR, parse(q, missingAuthority, 3));
        byte[] positive = response(q, 0, ORDINARY);
        for (int n = 0; n < positive.length; n++) {
            assertEquals(ERROR, parse(q, Arrays.copyOf(positive, n), 0));
        }
        positive[positive.length - 15] = (byte)(positive.length - 16);
        assertEquals(ERROR, parse(q, positive, 0));
    }

    @Test public void followsOnlyRelatedCname() throws Exception {
        NetworkProbe.Test q = NetworkProbe.Test.GOOGLE4;
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(data);
        out.write(response(q, 0));
        out.writeShort(0xc00c);
        out.writeShort(5);
        out.writeShort(1);
        out.writeInt(100);
        out.writeShort(8);
        int alias = data.size();
        out.writeByte(5);
        out.writeBytes("alias");
        out.writeShort(0xc010); // google.com in the original question
        out.writeShort(0xc000 | alias);
        out.writeShort(1);
        out.writeShort(1);
        out.writeInt(100);
        out.writeShort(4);
        out.write(GOOGLE);
        byte[] packet = data.toByteArray();
        packet[7] = 2;
        assertEquals(STRICT, parse(q, packet, 0));
        packet[packet.length - 15] = 0x10;
        assertEquals(EMPTY, parse(q, packet, 0));
    }
}
