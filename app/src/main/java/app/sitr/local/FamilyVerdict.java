package app.sitr.local;

import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;

/** Additional signal from an authenticated family resolver. Never forward its addresses to apps. */
enum FamilyVerdict {
    BLOCK, CLEAR, UNKNOWN;

    private static final int A = 1, CNAME = 5, AAAA = 28, OPT = 41;

    static FamilyVerdict classify(byte[] query, byte[] reply) {
        if (query == null || reply == null || query.length > 65535 || reply.length > 65535
                || !DnsPacket.matches(query, reply) || (query[2] & 0xfe) != 0 || (query[3] & 0xcf) != 0
                || (reply[2] & 2) != 0 || (reply[3] & 0x40) != 0) return UNKNOWN;
        int rcode = reply[3] & 15;
        if (rcode != 0 && rcode != 5) return UNKNOWN;
        try {
            Wire in = new Wire(reply);
            String question = in.name();
            int type = in.word();
            if ((type != A && type != AAAA) || in.word() != 1 || !validQuery(query, in.pos)) return UNKNOWN;
            int answers = in.wordAt(6), authority = in.wordAt(8), extra = in.wordAt(10);
            int total = answers + authority + extra;
            if (total > 128 || (rcode == 5 && answers != 0)) return UNKNOWN;

            Map<String, String> aliases = new HashMap<>();
            Map<String, FamilyVerdict> addresses = new HashMap<>();
            boolean optSeen = false, denied = false;
            for (int i = 0; i < total; i++) {
                if (in.rootOpt()) {
                    if (optSeen || i < answers + authority) return UNKNOWN;
                    optSeen = true;
                    denied = in.options();
                    continue;
                }
                String owner = in.name();
                int record = in.word();
                if (record == OPT || in.word() != 1) return UNKNOWN;
                in.pos += 4; // TTL
                int size = in.word(), end = in.pos + size;
                if (end > reply.length || (record == A && size != 4) || (record == AAAA && size != 16))
                    return UNKNOWN;
                if (record == CNAME) {
                    String target = in.name();
                    if (in.pos != end || (i < answers && aliases.put(owner, target) != null)) return UNKNOWN;
                } else if (i < answers && record == type) {
                    FamilyVerdict value = address(reply, in.pos, size);
                    FamilyVerdict previous = addresses.put(owner, value);
                    if (previous != null && previous != value) return UNKNOWN;
                }
                in.pos = end;
            }
            if (in.pos != reply.length) return UNKNOWN;
            // Only the requested name or its alias chain can supply an address verdict.
            String name = question;
            for (int hops = 0; aliases.containsKey(name); hops++) {
                if (hops >= 12 || addresses.containsKey(name)) return UNKNOWN;
                name = aliases.get(name);
            }
            FamilyVerdict address = addresses.get(name);
            if (denied) return address == CLEAR ? UNKNOWN : BLOCK;
            return address == null ? UNKNOWN : address;
        } catch (IndexOutOfBoundsException | IllegalArgumentException malformed) {
            return UNKNOWN;
        }
    }

    private static boolean validQuery(byte[] query, int questionEnd) {
        Wire in = new Wire(query);
        if (in.wordAt(6) != 0 || in.wordAt(8) != 0) return false;
        in.pos = questionEnd;
        if (in.wordAt(10) == 1 && in.rootOpt()) in.options();
        else if (in.wordAt(10) != 0) return false;
        return in.pos == query.length;
    }

    private static FamilyVerdict address(byte[] wire, int start, int size) {
        // AdGuard family-block.dns.adguard.com and standard-block.dns.adguard.com.
        if (size == 4 && wire[start] == 94 && (wire[start + 1] & 255) == 140 && wire[start + 2] == 14
                && (wire[start + 3] == 35 || wire[start + 3] == 33)) return BLOCK;
        for (int i = start; i < start + size; i++) if (wire[i] != 0) return CLEAR;
        return BLOCK; // 0.0.0.0 or ::
    }

    private static final class Wire {
        final byte[] data;
        final BitSet labels = new BitSet();
        int pos = 12;

        Wire(byte[] data) { this.data = data; }

        int wordAt(int p) { return (data[p] & 255) << 8 | (data[p + 1] & 255); }
        int word() {
            int value = wordAt(pos);
            pos += 2;
            return value;
        }

        // Keep label boundaries in the key. A pointer must reference a previously read label.
        String name() {
            StringBuilder key = new StringBuilder();
            int start = pos, resume = -1, jumps = 0;
            while (true) {
                labels.set(pos);
                int size = data[pos++] & 255;
                if (size == 0) {
                    if (resume >= 0) pos = resume;
                    return key.toString();
                }
                if ((size & 0xc0) == 0xc0) {
                    int target = (size & 63) << 8 | (data[pos++] & 255);
                    if (target >= start || !labels.get(target) || ++jumps > 16) throw new IllegalArgumentException();
                    if (resume < 0) resume = pos;
                    pos = target;
                    continue;
                }
                if (size > 63 || key.length() + 1 + size > 254) throw new IllegalArgumentException();
                key.append((char) size);
                for (int i = 0; i < size; i++) {
                    int c = data[pos++] & 255;
                    key.append((char) (c >= 'A' && c <= 'Z' ? c + 32 : c));
                }
            }
        }

        boolean rootOpt() { return data[pos] == 0 && wordAt(pos + 1) == OPT; }

        boolean options() {
            pos += 5; // root, type and UDP payload size
            if (word() != 0) throw new IllegalArgumentException(); // extended RCODE and EDNS version
            pos += 2; // flags
            int size = word(), end = pos + size;
            if (end > data.length) throw new IllegalArgumentException();
            boolean denied = false;
            while (pos < end) {
                int option = word(), length = word();
                if (pos + length > end) throw new IllegalArgumentException();
                if (option == 15) {
                    if (length < 2) throw new IllegalArgumentException();
                    int code = wordAt(pos);
                    // RFC 8914: Blocked, Censored and Filtered. Prohibited concerns the client.
                    if (code == 15 || code == 16 || code == 17) denied = true;
                }
                pos += length;
            }
            return denied;
        }
    }
}
