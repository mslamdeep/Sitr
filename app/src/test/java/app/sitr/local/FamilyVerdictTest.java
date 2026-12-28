package app.sitr.local;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static app.sitr.local.FamilyVerdict.*;
import static org.junit.Assert.assertEquals;

public class FamilyVerdictTest {
    private static final byte[] A = question(1), AAAA = question(28);
    private static final byte[] ZERO = new byte[4], OTHER = {93, (byte)184, (byte)216, 34};

    private static byte[] question(int type) {
        return new byte[]{12, 34, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0,
                7, 'e', 'x', 'a', 'm', 'p', 'l', 'e', 3, 'c', 'o', 'm', 0, 0, (byte)type, 0, 1};
    }

    private static byte[] reply(byte[] query, int answers, byte[]... records) {
        ByteBuffer b = ByteBuffer.allocate(1024);
        b.put(query).putShort(2, (short)0x8180).putShort(6, (short)answers)
                .putShort(10, (short)(records.length - answers));
        for (byte[] record : records) b.put(record);
        return Arrays.copyOf(b.array(), b.position());
    }

    private static byte[] rr(int ownerOffset, int type, byte[] data) {
        return ByteBuffer.allocate(12 + data.length).putShort((short)(0xc000 | ownerOffset))
                .putShort((short)type).putShort((short)1).putInt(30).putShort((short)data.length).put(data).array();
    }

    private static byte[] ede(int code) {
        return new byte[]{0, 0, 41, 4, (byte)208, 0, 0, 0, 0, 0, 6, 0, 15, 0, 2, 0, (byte)code};
    }

    @Test public void onlyExactBlockAddressesInRequestedFamily() {
        for (byte[] ip : new byte[][] {ZERO, {94, (byte)140, 14, 35}, {94, (byte)140, 14, 33}})
            assertEquals(BLOCK, classify(A, reply(A, 1, rr(12, 1, ip))));
        assertEquals(BLOCK, classify(AAAA, reply(AAAA, 1, rr(12, 28, new byte[16]))));
        byte[] v6 = new byte[16];
        v6[15] = 1;
        assertEquals(CLEAR, classify(AAAA, reply(AAAA, 1, rr(12, 28, v6))));
        for (byte[] ip : new byte[][] {OTHER, {94, (byte)140, 14, 15}, {94, (byte)140, 14, 34}, {1, 1, 1, 3}})
            assertEquals(CLEAR, classify(A, reply(A, 1, rr(12, 1, ip))));
        assertEquals(UNKNOWN, classify(A, reply(A, 1, rr(12, 28, new byte[16]))));
        assertEquals(UNKNOWN, classify(A, reply(A, 2, rr(12, 1, ZERO), rr(12, 1, OTHER))));
    }

    @Test public void followOnlyTheAnswerChain() {
        byte[] alias = rr(12, 5, new byte[]{3, 'w', 'w', 'w', (byte)0xc0, 12});
        int target = A.length + 12;
        assertEquals(BLOCK, classify(A, reply(A, 2, alias, rr(target, 1, ZERO))));
        assertEquals(CLEAR, classify(A, reply(A, 2, alias, rr(target, 1, OTHER))));
        assertEquals(UNKNOWN, classify(A, reply(A, 1, alias)));
        assertEquals(UNKNOWN, classify(A, reply(A, 2, alias, rr(12, 1, ZERO))));
        assertEquals(UNKNOWN, classify(A, reply(A, 1, rr(20, 1, ZERO)))); // owner is com
        assertEquals(UNKNOWN, classify(A, reply(A, 0, rr(12, 1, ZERO)))); // additional only
        assertEquals(CLEAR, classify(A, reply(A, 1, rr(12, 1, OTHER), rr(12, 1, ZERO))));
        assertEquals(UNKNOWN, classify(A, reply(A, 1, rr(12, 5, new byte[]{(byte)0xc0, 12}))));
    }

    @Test public void onlyExplicitFilteringOptionsInOneAdditionalOpt() {
        for (int code : new int[]{15, 16, 17}) {
            byte[] denied = reply(A, 0, ede(code));
            assertEquals(BLOCK, classify(A, denied));
            denied[3] |= 5;
            assertEquals(BLOCK, classify(A, denied));
        }
        for (int code : new int[]{0, 4, 13, 18, 22, 23})
            assertEquals(UNKNOWN, classify(A, reply(A, 0, ede(code))));
        assertEquals(UNKNOWN, classify(A, reply(A, 1, ede(15))));
        assertEquals(UNKNOWN, classify(A, reply(A, 0, ede(15), ede(16))));
        assertEquals(UNKNOWN, classify(A, reply(A, 1, rr(12, 1, OTHER), ede(17))));
        for (int index : new int[]{5, 6, 10, 14}) {
            byte[] bad = ede(15);
            bad[index]++;
            assertEquals(UNKNOWN, classify(A, reply(A, 0, bad)));
        }
    }

    @Test public void failuresAbsenceAndOtherTypesAreNotDenials() {
        assertEquals(UNKNOWN, classify(A, null));
        assertEquals(UNKNOWN, classify(null, reply(A, 1, rr(12, 1, ZERO))));
        assertEquals(UNKNOWN, classify(A, reply(A, 0)));
        for (int code : new int[]{1, 2, 3, 4, 5}) {
            byte[] error = reply(A, 0);
            error[3] |= code;
            assertEquals(UNKNOWN, classify(A, error));
            if (code != 5) {
                byte[] withEde = reply(A, 0, ede(17));
                withEde[3] |= code;
                assertEquals(UNKNOWN, classify(A, withEde));
            }
        }
        for (int type : new int[]{5, 15, 16, 64, 65, 255}) {
            byte[] q = question(type);
            assertEquals(UNKNOWN, classify(q, reply(q, 1, rr(12, 1, ZERO), ede(15))));
        }
    }

    @Test public void malformedOrMismatchedPacketsNeverProveBlocking() {
        byte[] answer = reply(A, 1, rr(12, 1, ZERO), ede(17));
        for (int i = 0; i < answer.length; i++)
            assertEquals(UNKNOWN, classify(A, Arrays.copyOf(answer, i)));
        assertEquals(UNKNOWN, classify(A, Arrays.copyOf(answer, answer.length + 1)));
        for (int index : new int[]{0, 5, 7, 11, 13, 26, 28, A.length + 5}) {
            byte[] bad = answer.clone();
            bad[index]++;
            assertEquals(UNKNOWN, classify(A, bad));
        }
        answer[13] = 'E';
        assertEquals(BLOCK, classify(A, answer));
        answer[2] |= 2;
        assertEquals(UNKNOWN, classify(A, answer));
        for (int target : new int[]{0, 13, A.length, 4000})
            assertEquals(UNKNOWN, classify(A, reply(A, 1, rr(target, 1, ZERO))));
        assertEquals(UNKNOWN, classify(A, reply(A, 1, rr(12, 1, new byte[3]))));
        assertEquals(UNKNOWN, classify(Arrays.copyOf(A, A.length + 1), reply(A, 1, rr(12, 1, ZERO))));
    }
}
