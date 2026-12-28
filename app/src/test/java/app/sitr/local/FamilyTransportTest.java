package app.sitr.local;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Assume;
import org.junit.Test;

import static app.sitr.local.FamilyTransport.*;
import static app.sitr.local.FilterResolver.Endpoint.*;
import static org.junit.Assert.*;

public class FamilyTransportTest {
    private static final int CONTROLS = NetworkProbe.Test.values().length;

    private static byte[] questionForCaller() throws IOException {
        byte[] wire = question(NetworkProbe.Test.CONTROL4);
        wire[0] = 0x22;
        return wire;
    }

    private static byte[] reply(byte[] request) throws IOException {
        NetworkProbe.Test test = NetworkProbe.Test.values()[request[1] & 255];
        byte[] result = request.clone();
        result[2] = (byte) 0x81;
        result[3] = (byte) 0x80;
        if (test == NetworkProbe.Test.BLOCK4 || test == NetworkProbe.Test.BLOCK6) {
            result[3] |= 3;
            return result;
        }
        String ip = switch (test) {
            case GOOGLE4 -> "216.239.38.120";
            case GOOGLE6 -> "2001:4860:4802:32::78";
            case YOUTUBE -> "216.239.38.119";
            case YOUTUBE6 -> "2001:4860:4802:32::77";
            default -> test.type == 1 ? "104.20.23.154" : "2606:4700:10::6814:179a";
        };
        result[7] = 1;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataOutputStream record = new DataOutputStream(out);
        record.write(result);
        record.writeShort(0xc00c);
        record.writeShort(test.type);
        record.writeShort(1);
        record.writeInt(40);
        byte[] address = InetAddress.getByName(ip).getAddress();
        record.writeShort(address.length);
        record.write(address);
        return out.toByteArray();
    }

    private static FilterResolver.Session session(FamilyTransport.Exchange endpoint) {
        return new FilterResolver.Session() {
            @Override public byte[] exchange(byte[] query, long deadline) throws IOException {
                return endpoint.ask(query);
            }
            @Override public void close() {}
        };
    }

    @Test public void nullNetworkCannotUseDefaultNetwork() {
        assertEquals(UNAVAILABLE, probe(null));
        assertThrows(IllegalArgumentException.class, () -> FilterResolver.onNetwork(null, DOH));
        assertThrows(IllegalArgumentException.class,
                () -> new FilterResolver(endpoint -> session(FamilyTransportTest::reply), UNAVAILABLE));
    }

    @Test public void eachEndpointMustPassEveryFamilyControl() throws Exception {
        assertEquals(8, CONTROLS);
        assertTrue(verified(FamilyTransportTest::reply));
        for (NetworkProbe.Test missing : NetworkProbe.Test.values()) {
            assertFalse(verified(q -> (q[1] & 255) == missing.ordinal() ? null : reply(q)));
        }
        assertFalse(verified(q -> {
            byte[] answer = reply(q);
            answer[1] ^= 1;
            return answer;
        }));
        assertFalse(verified(q -> {
            byte[] answer = reply(q);
            answer[13] ^= 1;
            return answer;
        }));
        assertFalse(verified(q -> {
            byte[] answer = reply(q);
            if (q[1] == NetworkProbe.Test.YOUTUBE6.ordinal()) answer[answer.length - 1] = 0x78;
            return answer;
        }));
    }

    @Test public void forcedProbesUseBackupBeforeChangingTransport() {
        List<FilterResolver.Endpoint> tried = new ArrayList<>();
        try (FilterResolver client = new FilterResolver(endpoint -> {
            tried.add(endpoint);
            return session(q -> {
                if (endpoint != DOT4_BACKUP) throw new IOException("Primary unavailable");
                return reply(q);
            });
        }, DOT)) {
            assertEquals(DOT, client.probeTransport());
            assertEquals(Arrays.asList(DOT4, DOT4_BACKUP), tried);
            assertFalse(client.prefersHttps());
        }
        tried.clear();
        try (FilterResolver client = new FilterResolver(endpoint -> {
            tried.add(endpoint);
            return session(q -> {
                if (endpoint != DOH4_BACKUP) throw new IOException("Unavailable");
                return reply(q);
            });
        }, DOT)) {
            assertEquals(DOH, client.probeTransport());
            assertTrue(client.prefersHttps());
            assertEquals(Arrays.asList(DOT4, DOT4_BACKUP, DOT6, DOT6_BACKUP, DOH4, DOH4_BACKUP), tried);
        }
    }

    @Test public void failedControlsNeverReceiveCallerTrafficOrBorrowAnswers() throws Exception {
        List<FilterResolver.Endpoint> forwarded = new ArrayList<>();
        try (FilterResolver resolver = new FilterResolver(endpoint -> session(q -> {
            if (q[0] == 0x22) forwarded.add(endpoint);
            byte[] answer = reply(q);
            if (endpoint.transport == DOT && q[1] == NetworkProbe.Test.GOOGLE4.ordinal()) {
                answer[answer.length - 1] = 119;
            }
            if (endpoint.transport == DOH && q[1] == NetworkProbe.Test.YOUTUBE6.ordinal()) {
                answer[answer.length - 1] = 0x78;
            }
            return answer;
        }), DOH)) {
            assertEquals(UNAVAILABLE, resolver.probeTransport());
            assertThrows(IOException.class, () -> resolver.resolve(questionForCaller()));
            assertTrue(forwarded.isEmpty());
        }
    }

    @Test public void automaticFallbackRechecksEveryNewConnectionAndResetsAfterHandoff() throws Exception {
        List<FilterResolver.Endpoint> opened = new ArrayList<>();
        AtomicInteger controls = new AtomicInteger();
        try (FilterResolver resolver = new FilterResolver(endpoint -> {
            opened.add(endpoint);
            return session(q -> {
                if (endpoint.transport == DOT && opened.size() == 1) throw new IOException("Blocked");
                if (q[0] == 0x22) assertEquals(CONTROLS, controls.get());
                else controls.incrementAndGet();
                return reply(q);
            });
        }, DOT)) {
            byte[] query = questionForCaller();
            assertArrayEquals(reply(query), resolver.resolve(query));
            assertArrayEquals(reply(query), resolver.resolve(query));
            assertTrue(resolver.prefersHttps());
            assertEquals(Arrays.asList(DOT4, DOH4), opened);
            controls.set(0);
            resolver.networkChanged();
            assertFalse(resolver.prefersHttps());
            assertArrayEquals(reply(query), resolver.resolve(query));
            assertEquals(Arrays.asList(DOT4, DOH4, DOT4), opened);
        }
    }

    @Test public void routeChangeDuringLastControlInvalidatesWholeAttempt() {
        FilterResolver[] current = new FilterResolver[1];
        AtomicInteger attempts = new AtomicInteger();
        try (FilterResolver resolver = new FilterResolver(endpoint -> {
            attempts.incrementAndGet();
            return session(q -> {
                if (q[1] == (CONTROLS - 1)) current[0].networkChanged();
                return reply(q);
            });
        }, DOT)) {
            current[0] = resolver;
            assertThrows(IOException.class, () -> resolver.resolve(questionForCaller()));
            assertEquals(1, attempts.get());
            assertEquals(UNAVAILABLE, resolver.probeTransport());
            assertEquals(2, attempts.get());
        }
    }

    @Test public void mismatchedOrMalformedUserReplyFailsClosed() throws Exception {
        byte[] query = questionForCaller();
        for (int damage : new int[] {0, 2, 7, 13, query.length, query.length + 11}) {
            try (FilterResolver resolver = new FilterResolver(endpoint -> session(q -> {
                byte[] response = reply(q);
                if (q[0] == 0x22) response[damage] ^= 2;
                return response;
            }), DOT)) {
                assertThrows(IOException.class, () -> resolver.resolve(query));
            }
        }
        assertThrows(IOException.class, () -> FilterResolver.validate(null, true));
        byte[] answer = reply(query);
        for (int size = 0; size < answer.length; size++) {
            byte[] incomplete = Arrays.copyOf(answer, size);
            assertThrows(IOException.class, () -> FilterResolver.validate(incomplete, true));
        }
    }

    @Test public void malformedHttpsStatusAndHeadersNeverPass() {
        for (String bad : new String[] {"HTTP/1.1 200 OK\nmalformed\r\n",
                "HTTP/1.1 200 OK\r\nBad Field: value\r\n",
                "HTTP/1.1 200 OK\r\nContent-Type: application/dns-message\r\n"}) {
            String header = bad + "Content-Length: 61\r\nContent-Type: application/dns-message\r\n\r\n";
            DataInputStream stream = new DataInputStream(
                    new ByteArrayInputStream(header.getBytes(StandardCharsets.US_ASCII)));
            assertThrows(IOException.class, () -> FilterResolver.readHttpsLength(stream, Long.MAX_VALUE));
        }
    }

    /** Explicit opt-in. Verify both transports on both Family IPv4 addresses, including A and AAAA. */
    @Test public void liveFamilyEndpointsWhenRequested() throws Exception {
        Assume.assumeTrue("1".equals(System.getenv("SITR_LIVE_FAMILY")));
        for (FilterResolver.Endpoint wanted : new FilterResolver.Endpoint[]{DOT4, DOT4_BACKUP, DOH4, DOH4_BACKUP}) {
            AtomicInteger attempts = new AtomicInteger();
            // probeTransport always tests both IPv4 DoT servers then both IPv6 DoT servers
            // before attempting DoH. Deny every socket except the exact requested address.
            int index = switch (wanted) {
                case DOT4 -> 1;
                case DOT4_BACKUP -> 2;
                case DOH4 -> 5;
                case DOH4_BACKUP -> 6;
                default -> throw new AssertionError(wanted);
            };
            try (FilterResolver client = new FilterResolver(socket -> attempts.incrementAndGet() == index)) {
                assertEquals(wanted.name(), wanted.transport, client.probeTransport());
                assertEquals(index, attempts.get());
            }
        }
    }
}
