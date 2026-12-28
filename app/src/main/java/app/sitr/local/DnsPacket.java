package app.sitr.local;

import java.util.Arrays;

/** The TUN routes only these two synthetic DNS addresses. No general IP forwarding. */
final class DnsPacket {
    static final String DNS4 = "192.0.2.53";
    static final String DNS6 = "2001:db8:5349::53";
    static final int MTU = 8192;
    private static final byte[] V4 = {(byte)192, 0, 2, 53};
    private static final byte[] V6 = {0x20, 1, 0x0d, (byte)0xb8, 0x53, 0x49,
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0x53};
    private final byte[] client;
    private final int port;
    private final int questionEnd;
    final byte[] query;

    private DnsPacket(byte[] client, int port, byte[] query, int questionEnd) {
        this.client = client;
        this.port = port;
        this.query = query;
        this.questionEnd = questionEnd;
    }

    // Reject fragmented packets, extension chains and non-DNS traffic. Buffers from
    // the TUN reader are reused immediately, so copy just the fields needed later.
    static DnsPacket parse(byte[] packet, int length) {
        if (length < 20 || length > packet.length || length > MTU) return null;
        int ip, source;
        byte[] server;
        if (packet[0] == 0x45) {
            if (packet[9] != 17 || read16(packet, 2) != length ||
                    (read16(packet, 6) & 0xbfff) != 0 || fold(sum(packet, 0, 20)) != 0xffff) {
                return null;
            }
            ip = 20;
            source = 12;
            server = V4;
        } else if ((packet[0] & 0xf0) == 0x60) {
            if (length < 40 || packet[6] != 17 || read16(packet, 4) != length - 40) return null;
            ip = 40;
            source = 8;
            server = V6;
        } else return null;

        int udpSize = length - ip;
        if (udpSize < 8 + 12 + 5 || read16(packet, ip) == 0 || read16(packet, ip + 2) != 53
                || read16(packet, ip + 4) != udpSize) return null;
        for (int i = 0; i < server.length; i++) {
            if (packet[source + server.length + i] != server[i]) return null;
        }
        if (server == V6 || read16(packet, ip + 6) != 0) {
            if (read16(packet, ip + 6) == 0 || udpSum(packet, source, ip, udpSize) != 0xffff) return null;
        }

        byte[] question = Arrays.copyOfRange(packet, ip + 8, length);
        if ((question[2] & 0xfa) != 0 || read16(question, 6) != 0 || read16(question, 8) != 0) {
            return null;
        }
        int end = questionEnd(question);
        if (end < 0) return null;
        return new DnsPacket(Arrays.copyOfRange(packet, source, source + server.length),
                read16(packet, ip), question, end);
    }

    private static int questionEnd(byte[] wire) {
        if (wire.length < 17 || read16(wire, 4) != 1) return -1;
        int pos = 12;
        while (pos < wire.length) {
            int size = wire[pos++] & 255;
            if (size > 63 || pos + size - 12 > 255) return -1;
            if (size == 0) return pos + 4 <= wire.length ? pos + 4 : -1;
            pos += size;
        }
        return -1;
    }

    static boolean matches(byte[] query, byte[] answer) {
        int end = questionEnd(query);
        if (end < 0 || questionEnd(answer) != end || read16(answer, 0) != read16(query, 0)
                || (answer[2] & 0xf8) != 0x80) return false;
        for (int i = 12; i < end; i++) {
            if (answer[i] == query[i]) continue;
            if (i >= end - 4 || asciiLower(answer[i]) != asciiLower(query[i])) return false;
        }
        return true;
    }

    private static int asciiLower(int value) {
        return value >= 'A' && value <= 'Z' ? value + 32 : value;
    }

    // Null means the authenticated resolver failed. Return SERVFAIL without
    // forwarding the original question to another resolver.
    byte[] reply(byte[] answer) {
        int ip = client.length == 4 ? 20 : 40;
        if (answer == null || !matches(query, answer) || answer.length > MTU - ip - 8) {
            boolean truncated = answer != null && answer.length > MTU - ip - 8 && matches(query, answer);
            answer = Arrays.copyOf(query, questionEnd);
            answer[2] = (byte) (0x80 | (query[2] & 1) | (truncated ? 2 : 0));
            answer[3] = (byte) (0x80 | (query[3] & 0x10) | (truncated ? 0 : 2));
            Arrays.fill(answer, 6, 12, (byte) 0);
        }
        int udp = 8 + answer.length;
        byte[] packet = new byte[ip + udp];
        int source = ip == 20 ? 12 : 8;
        System.arraycopy(ip == 20 ? V4 : V6, 0, packet, source, client.length);
        System.arraycopy(client, 0, packet, source + client.length, client.length);
        if (ip == 20) {
            packet[0] = 0x45;
            write16(packet, 2, packet.length);
            packet[8] = 64;
            packet[9] = 17;
            write16(packet, 10, ~fold(sum(packet, 0, 20)));
        } else {
            packet[0] = 0x60;
            write16(packet, 4, udp);
            packet[6] = 17;
            packet[7] = 64;
        }
        write16(packet, ip, 53);
        write16(packet, ip + 2, port);
        write16(packet, ip + 4, udp);
        System.arraycopy(answer, 0, packet, ip + 8, answer.length);
        int check = 0xffff ^ udpSum(packet, source, ip, udp);
        write16(packet, ip + 6, check == 0 ? 0xffff : check);
        return packet;
    }

    private static int read16(byte[] b, int pos) {
        return (b[pos] & 255) << 8 | (b[pos + 1] & 255);
    }

    private static void write16(byte[] b, int pos, int n) {
        b[pos] = (byte) (n >>> 8);
        b[pos + 1] = (byte) n;
    }

    // The TUN reader reuses an MTU-sized buffer. Bytes beyond this datagram
    // can be from a previous read and must never enter the pseudo-header or sum.
    private static int udpSum(byte[] data, int source, int ip, int size) {
        return fold(sum(data, source, ip - source) + 17 + size + sum(data, ip, size));
    }

    private static int sum(byte[] b, int pos, int length) {
        int sum = 0, end = pos + length;
        for (; pos + 1 < end; pos += 2) sum += read16(b, pos);
        if (pos < end) sum += (b[pos] & 255) << 8;
        return sum;
    }

    private static int fold(int sum) {
        while (sum >>> 16 != 0) sum = (sum & 0xffff) + (sum >>> 16);
        return sum;
    }
}
