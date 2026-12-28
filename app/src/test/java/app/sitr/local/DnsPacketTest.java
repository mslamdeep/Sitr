package app.sitr.local;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

/** Dependency-free JVM tests. The optional --live check queries only example.com. */
public final class DnsPacketTest {
    private static final byte[] QUERY = {
            0x12, 0x34, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0,
            7, 'e', 'x', 'a', 'm', 'p', 'l', 'e', 3, 'c', 'o', 'm', 0, 0, 1, 0, 1
    };

    private static void require(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }

    private static int checksum(byte[] data, int len) {
        long sum = 0;
        for (int i = 0; i < len; i++) sum += (data[i] & 0xffL) << (i % 2 == 0 ? 8 : 0);
        while (sum > 65535) sum = (sum / 65536) + (sum % 65536);
        return 65535 - (int)sum;
    }

    private static int udpCheck(byte[] frame, int ip) {
        int udp = frame.length - ip;
        ByteBuffer b = ByteBuffer.allocate((ip == 20 ? 12 : 40) + udp);
        if (ip == 20) b.put(frame, 12, 8).putShort((short)17).putShort((short)udp);
        else b.put(frame, 8, 32).putInt(udp).putInt(17);
        b.put(frame, ip, udp);
        return checksum(b.array(), b.capacity());
    }

    private static byte[] frame(boolean v6, byte[] payload) throws Exception {
        int ip = v6 ? 40 : 20;
        int udp = 8 + payload.length;
        ByteBuffer b = ByteBuffer.allocate(ip + udp);
        if (v6) {
            b.putInt(0x60000000).putShort((short)udp).put((byte)17).put((byte)64);
            b.put(InetAddress.getByName("2001:db8:5349::1").getAddress());
            b.put(InetAddress.getByName(DnsPacket.DNS6).getAddress());
        } else {
            b.putShort((short)0x4500).putShort((short)(ip + udp)).putInt(0x12344000);
            b.putShort((short)0x4011).putShort((short)0);
            b.put(InetAddress.getByName("192.0.2.1").getAddress());
            b.put(InetAddress.getByName(DnsPacket.DNS4).getAddress());
            b.putShort(10, (short)checksum(b.array(), 20));
        }
        b.putShort((short)54321).putShort((short)53).putShort((short)udp).putShort((short)0);
        b.put(payload);
        int c = udpCheck(b.array(), ip);
        b.putShort(ip + 6, (short)(c == 0 ? 0xffff : c));
        return b.array();
    }

    private static void testFamily(boolean ipv6) throws Exception {
        int ip = ipv6 ? 40 : 20;
        byte[] f = frame(ipv6, QUERY);
        DnsPacket p = DnsPacket.parse(f, f.length);
        require(p != null && Arrays.equals(p.query, QUERY), "valid query");
        byte[] reused = Arrays.copyOf(f, DnsPacket.MTU);
        Arrays.fill(reused, f.length, reused.length, (byte) 0xa5);
        DnsPacket fromTun = DnsPacket.parse(reused, f.length);
        require(fromTun != null && Arrays.equals(fromTun.query, QUERY), "packet in partially filled TUN buffer");
        reused[f.length - 1] ^= 1;
        require(DnsPacket.parse(reused, f.length) == null, "corrupt datagram in reused buffer");
        require(Arrays.equals(fromTun.query, QUERY), "reader must own query after TUN reuses buffer");
        for (int length = -1; length < f.length; length++) {
            require(DnsPacket.parse(f, length) == null, "truncated packet");
        }
        require(DnsPacket.parse(f, f.length + 1) == null, "bad bound");
        for (int i = 0; i < f.length; i++) {
            byte[] corrupted = f.clone();
            corrupted[i] ^= 1;
            if (ipv6 && (i <= 3 || i == 7)) continue; // traffic class, flow label, hop limit
            require(DnsPacket.parse(corrupted, corrupted.length) == null, "bad checksum/header " + i);
        }
        ByteBuffer.wrap(f).putShort(ip + 6, (short)0);
        require((DnsPacket.parse(f, f.length) == null) == ipv6, "zero checksums only on IPv4");

        byte[] answer = QUERY.clone();
        answer[2] = (byte)0x81;
        answer[3] = (byte)0x83;
        byte[] reply = p.reply(answer);
        require(udpCheck(reply, ip) == 0, "reply checksum");
        if (!ipv6) require(checksum(reply, 20) == 0, "IPv4 header checksum");
        require(Arrays.equals(Arrays.copyOfRange(reply, ip + 8, reply.length), answer), "DNS response");
        int address = ipv6 ? 16 : 4;
        require(Arrays.equals(Arrays.copyOfRange(reply, ip - address, ip),
                Arrays.copyOfRange(f, ip - 2 * address, ip - address)), "destination");
        require(Arrays.equals(Arrays.copyOfRange(reply, ip - 2 * address, ip - address),
                Arrays.copyOfRange(f, ip - address, ip)), "source");
        require(ByteBuffer.wrap(reply).getInt(ip) == ((53 << 16) | 54321), "ports");
        require((reply[ip + 11] & 15) == 3, "NXDOMAIN preserved");
        answer[0] ^= 1;
        require(!DnsPacket.matches(QUERY, answer), "wrong ID");
        require((p.reply(answer)[ip + 11] & 15) == 2, "mismatched reply fails closed");
        answer[0] ^= 1;
        answer[13] = 'E';
        require(DnsPacket.matches(QUERY, answer), "case-insensitive hostname");
        answer[13] = 'q';
        require(!DnsPacket.matches(QUERY, answer), "wrong question");
        answer[13] = 'e';
        byte[] failed = p.reply(null);
        require((failed[ip + 11] & 15) == 2 && udpCheck(failed, ip) == 0, "SERVFAIL");
        byte[] huge = p.reply(Arrays.copyOf(answer, DnsPacket.MTU));
        require((huge[ip + 10] & 2) != 0 && huge.length < DnsPacket.MTU, "truncation");
        byte[] withOpt = Arrays.copyOf(QUERY, QUERY.length + 11);
        withOpt[11] = 1;
        withOpt[QUERY.length + 2] = 41;
        withOpt[QUERY.length + 3] = 16;
        f = frame(ipv6, withOpt);
        p = DnsPacket.parse(f, f.length);
        require(p != null && p.query.length == withOpt.length, "EDNS");
        require(p.reply(null).length == ip + 8 + QUERY.length, "no trailing OPT on error");
        for (int i : new int[]{2, 4, 5, 6, 12, 20}) {
            byte[] malformed = QUERY.clone();
            malformed[i] = (byte)0xc0;
            f = frame(ipv6, malformed);
            require(DnsPacket.parse(f, f.length) == null, "malformed question at " + i);
        }
    }

    private static int readHeader(String header) throws IOException {
        byte[] wire = header.getBytes(StandardCharsets.US_ASCII);
        return FilterResolver.readHttpsLength(new DataInputStream(new ByteArrayInputStream(wire)), Long.MAX_VALUE);
    }

    private static void testHttps() throws IOException {
        String good = "HTTP/1.1 200 OK\r\ncontent-TYPE: application/dns-message\r\nContent-Length: 61\r\n\r\n";
        require(readHeader(good) == 61, "valid DoH frame");
        for (String bad : new String[] {
                good.replace("200", "302"), good.replace("application/dns-message", "text/html"),
                good.replace("61", "10"), good.replace("61", "65536"), good.replace("61", "-1"),
                good.replace("61", "61\r\nContent-Length: 61"),
                good.replace("61", "61\r\nTransfer-Encoding: chunked"),
                good.replace("61", "61\r\nContent-Encoding: gzip"),
                good.replace("61", "61\r\nX-Test: " + new String(new char[8200]).replace('\0', 'A')),
                good.replace("Content-Length: 61\r\n", ""), good.substring(0, good.length() - 1) }) {
            try {
                readHeader(bad);
                throw new AssertionError("bad DoH frame accepted");
            } catch (IOException expected) { /* must reject */ }
        }
    }

    public static void main(String[] args) throws Exception {
        testFamily(false);
        testFamily(true);
        testHttps();
        Random random = new Random(7139);
        for (int i = 0; i < 2000; i++) {
            byte[] data = new byte[random.nextInt(1024)];
            random.nextBytes(data);
            DnsPacket.parse(data, data.length);
            DnsPacket.matches(QUERY, data);
            byte[] shaped = frame((i & 1) == 0, data);
            DnsPacket.parse(shaped, shaped.length);
        }
        try (FilterResolver denied = new FilterResolver(socket -> false)) {
            require(!denied.probe(), "no transmission without protected socket");
        }
        System.out.println("IPv4/IPv6 DNS packets, strict DoH framing, malformed and fail-closed tests passed.");
        if (args.length == 0 || !"--live".equals(args[0])) return;
        AtomicInteger connections = new AtomicInteger();
        try (FilterResolver resolver = new FilterResolver(socket -> {
            connections.incrementAndGet();
            return true;
        })) {
            require(resolver.probe(), "CleanBrowsing TLS probe failed");
            byte[] first = resolver.resolve(QUERY);
            require(DnsPacket.matches(QUERY, first), "live reply");
            int count = connections.get();
            byte[] next = QUERY.clone();
            next[1]++;
            require(DnsPacket.matches(next, resolver.resolve(next)), "second live reply");
            require(count == connections.get(), "TLS reuse");
            resolver.networkChanged();
            require(resolver.probe() && connections.get() > count, "reconnect after network change");
            System.out.println("CleanBrowsing TLS lookups, session reuse and reconnection passed.");
        }
        // Refuse just the initial DoT socket so only an authenticated fallback can pass.
        AtomicInteger attempts = new AtomicInteger();
        try (FilterResolver fallback = new FilterResolver(socket -> attempts.incrementAndGet() > 1)) {
            byte[] answer = fallback.resolve(QUERY);
            require(fallback.prefersHttps() && attempts.get() == 2, "expected port 443");
            require(DnsPacket.matches(QUERY, answer) && (answer[3] & 15) == 0 && answer[7] != 0,
                    "live DoH answer");
            byte[] second = QUERY.clone();
            second[0]++;
            require(DnsPacket.matches(second, fallback.resolve(second)) && attempts.get() == 2, "DoH reuse");
            fallback.networkChanged();
            require(!fallback.prefersHttps(), "return to DoT after network switch");
            System.out.println("Forced DoH fallback to the same family filter and TLS reuse passed.");
        }
    }
}
