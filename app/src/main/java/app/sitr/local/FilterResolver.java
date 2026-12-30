package app.sitr.local;

import android.net.Network;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** CleanBrowsing first. An opted-in route can use verified AdGuard only after transport loss. */
final class FilterResolver implements Closeable {
    interface Protector { boolean protect(Socket socket); }

    // Addresses are numeric so neither transport needs a bootstrap DNS lookup.
    // Interleave protocols in automatic mode so blocked DoT promptly falls back.
    enum Endpoint {
        DOT4(FamilyTransport.DOT, "185.228.168.168"),
        DOH4(FamilyTransport.DOH, "185.228.168.168"),
        DOT4_BACKUP(FamilyTransport.DOT, "185.228.169.168"),
        DOH4_BACKUP(FamilyTransport.DOH, "185.228.169.168"),
        DOT6(FamilyTransport.DOT, "2a0d:2a00:1::"),
        DOH6(FamilyTransport.DOH, "2a0d:2a00:1::"),
        DOT6_BACKUP(FamilyTransport.DOT, "2a0d:2a00:2::"),
        DOH6_BACKUP(FamilyTransport.DOH, "2a0d:2a00:2::");

        final FamilyTransport transport;
        final String address;
        Endpoint(FamilyTransport transport, String address) {
            this.transport = transport;
            this.address = address;
        }
    }

    private static final String HTTPS_HOST = "doh.cleanbrowsing.org";
    private static final long BUDGET_MS = 4900;
    private static final long PRIMARY_WITH_BACKUP_MS = 2500;
    private static final long RETRY_DOT_MS = 60_000;
    private static final Endpoint[] ROUTES = Endpoint.values();
    static final ScheduledThreadPoolExecutor DEADLINES = new ScheduledThreadPoolExecutor(1, task -> {
        Thread t = new Thread(task, "Sitr-DNS-deadline");
        t.setDaemon(true);
        return t;
    });
    static { DEADLINES.setRemoveOnCancelPolicy(true); }

    private static long now() { return System.nanoTime() / 1_000_000L; }

    /** One serial TLS session per worker. The same verification gate is used for all sessions. */
    interface Session extends Closeable {
        byte[] exchange(byte[] query, long deadline) throws IOException;
        @Override void close();
    }
    interface Factory { Session create(Endpoint endpoint); }

    static final class TransportFailure extends IOException {
        TransportFailure() { super("Family transport unavailable"); }
    }

    // Reject protocol errors, broken frames, TLS verification failures and
    // policy-control failures. Only actual socket loss/timeout can change providers.
    static boolean connectionFailure(IOException failure) {
        return failure instanceof java.net.SocketException || failure instanceof SocketTimeoutException;
    }

    private final Factory factory;
    private final MultiDns extra;
    private final Set<Channel> channels = ConcurrentHashMap.newKeySet();
    // The pool outlives each physical route. Only channels holds a strong reference
    // so idle worker threads cannot retain closed networks or a destroyed service.
    private final ThreadLocal<WeakReference<Channel>> connections = new ThreadLocal<>();
    private volatile int generation;
    private volatile Endpoint preferred;
    private volatile long retryDotAt;
    private volatile boolean closed;

    FilterResolver(Protector protector) {
        this(endpoint -> new TlsSession(endpoint, null, protector), FamilyTransport.DOT);
    }

    static FilterResolver onNetwork(Network network, FamilyTransport verified) {
        return onNetwork(network, verified, socket -> true);
    }

    static FilterResolver onNetwork(Network network, FamilyTransport verified, Protector protector) {
        return onNetwork(network, verified, protector, false);
    }

    static FilterResolver onNetwork(Network network, FamilyTransport verified, Protector protector, boolean multi) {
        if (network == null || protector == null) throw new IllegalArgumentException("Missing DNS route");
        return new FilterResolver(endpoint -> new TlsSession(endpoint, network, protector), verified,
                multi ? new MultiDns((host, address) -> supplemental(host,address,network,protector)) : null);
    }

    static Session supplemental(String host, String address, Network network, Protector protector) {
        return new TlsSession(address,host,"/dns-query",network,protector);
    }

    FilterResolver(Factory factory, FamilyTransport verified) {
        this(factory,verified,null);
    }
    FilterResolver(Factory factory, FamilyTransport verified, MultiDns extra) {
        if (verified == null || verified == FamilyTransport.UNAVAILABLE) {
            throw new IllegalArgumentException("No verified family transport");
        }
        this.factory = factory;
        this.extra = extra;
        preferred = verified == FamilyTransport.DOH ? Endpoint.DOH4 : Endpoint.DOT4;
        retryDotAt = now() + RETRY_DOT_MS;
    }

    private static final class TlsSession implements Session {
        private final String address, host, path;
        private final Network network;
        private final Protector protector;
        private final Socket socket = new Socket(Proxy.NO_PROXY);
        private volatile SSLSocket secure;
        private DataInputStream input;
        private DataOutputStream output;

        TlsSession(Endpoint endpoint, Network network, Protector protector) {
            this(endpoint.address,endpoint.transport == FamilyTransport.DOH ? HTTPS_HOST : Policy.HOST,
                    endpoint.transport == FamilyTransport.DOH ? "/doh/family-filter/" : null, network,protector);
        }
        TlsSession(String address, String host, String path, Network network, Protector protector) {
            this.address=address;
            this.host=host;
            this.path=path;
            this.network = network;
            this.protector = protector;
        }

        private void connect(long deadline) throws IOException {
            // Force creation of the Android descriptor before either marking operation.
            socket.setTcpNoDelay(true);
            if (network != null) network.bindSocket(socket);
            if (!protector.protect(socket)) throw new IOException("Socket protection failed");
            int port = path!=null ? 443 : 853;
            socket.setSoTimeout(timeout(deadline, 1800));
            socket.connect(new InetSocketAddress(address, port), timeout(deadline, 1000));
            SSLSocketFactory tls = (SSLSocketFactory) SSLSocketFactory.getDefault();
            secure = (SSLSocket) tls.createSocket(socket, host, port, true);
            secure.setSoTimeout(timeout(deadline, 1800));
            SSLParameters options = secure.getSSLParameters();
            options.setEndpointIdentificationAlgorithm("HTTPS");
            options.setServerNames(Collections.singletonList(new SNIHostName(host)));
            secure.setSSLParameters(options);
            secure.startHandshake();
            input = new DataInputStream(new BufferedInputStream(secure.getInputStream()));
            output = new DataOutputStream(new BufferedOutputStream(secure.getOutputStream()));
        }

        @Override public byte[] exchange(byte[] query, long deadline) throws IOException {
            if (secure == null) connect(deadline);
            secure.setSoTimeout(timeout(deadline, 1800));
            boolean https = path!=null;
            if (https) {
                String request = "POST " + path + " HTTP/1.1\r\nHost: " + host +
                        "\r\nAccept: application/dns-message\r\nContent-Type: application/dns-message" +
                        "\r\nConnection: keep-alive\r\nContent-Length: " + query.length + "\r\n\r\n";
                output.write(request.getBytes(StandardCharsets.US_ASCII));
                // RFC 8484 recommends a zero ID for DoH. Check the wire ID before
                // restoring the local client's ID; never mutate its packet.
                output.writeShort(0);
                output.write(query, 2, query.length - 2);
            } else {
                output.writeShort(query.length);
                output.write(query);
            }
            output.flush();
            int length = https ? readHttpsLength(input, deadline) : input.readUnsignedShort();
            if (length < 12) throw new IOException("Short DNS response");
            byte[] answer = new byte[length];
            for (int pos = 0; pos < length;) {
                secure.setSoTimeout(timeout(deadline, 1800));
                int n = input.read(answer, pos, length - pos);
                if (n <= 0) throw new IOException("Short DNS body");
                pos += n;
            }
            if (https) {
                if (answer[0] != 0 || answer[1] != 0) throw new IOException("Unexpected DoH ID");
                answer[0] = query[0];
                answer[1] = query[1];
            }
            return answer;
        }

        @Override public void close() {
            closeSocket(socket);
            if (secure != null) closeSocket(secure);
        }
    }

    private static int timeout(long deadline, int cap) throws SocketTimeoutException {
        long left = deadline - now();
        if (left <= 0 || Thread.currentThread().isInterrupted()) throw new SocketTimeoutException("DNS deadline");
        return (int) Math.min(left, cap);
    }

    // This endpoint uses a single, explicit Content-Length. Reject redirects, mixed
    // framing, compressed bodies and oversized headers without following other URLs.
    static int readHttpsLength(DataInputStream input, long deadline) throws IOException {
        StringBuilder header = new StringBuilder();
        int tail = 0;
        while (tail != 0x0d0a0d0a) {
            if (now() >= deadline || header.length() >= 8192) throw new IOException("DoH header limit");
            int ch = input.readUnsignedByte();
            if ((ch < 32 && ch != 9 && ch != 13 && ch != 10) || ch > 126) {
                throw new IOException("Invalid DoH header");
            }
            tail = (tail << 8) | ch;
            header.append((char)ch);
        }
        String[] lines = header.toString().split("\r\n");
        if (lines.length == 0 || !lines[0].matches("HTTP/1\\.1 200 [^\\r\\n]*")) throw new IOException("DoH status");
        int length = -1;
        boolean dns = false;
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon < 1 || lines[i].indexOf('\r') >= 0 || lines[i].indexOf('\n') >= 0) {
                throw new IOException("Malformed DoH header");
            }
            String name = lines[i].substring(0, colon);
            String value = lines[i].substring(colon + 1).trim();
            if (!name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+") || name.equalsIgnoreCase("Transfer-Encoding")
                    || name.equalsIgnoreCase("Content-Encoding")) throw new IOException("DoH encoding");
            if (name.equalsIgnoreCase("Content-Type")) {
                if (dns || !"application/dns-message".equalsIgnoreCase(value)) throw new IOException("DoH media type");
                dns = true;
            }
            if (name.equalsIgnoreCase("Content-Length")) {
                if (length >= 0 || !value.matches("[0-9]{1,5}")) throw new IOException("DoH length");
                length = Integer.parseInt(value);
            }
        }
        if (!dns || length < 12 || length > 65535) throw new IOException("Invalid DoH frame");
        return length;
    }

    // DnsPacket.matches checks ID, flags and the entire question. Also validate the
    // declared record boundaries before returning arbitrary answers to a caller.
    private static int word(byte[] wire, int off) {
        return ((wire[off] & 255) << 8) | (wire[off + 1] & 255);
    }

    private static int nameEnd(byte[] wire, int pos) throws IOException {
        int resume = -1, expanded = 0;
        for (int i = 0; i < 128 && pos < wire.length; i++) {
            int length = wire[pos++] & 255;
            if (length == 0) return resume < 0 ? pos : resume;
            if ((length & 192) == 192 && pos < wire.length) {
                int target = ((length & 63) << 8) | (wire[pos++] & 255);
                if (target < 12 || target >= pos - 2) break;
                if (resume < 0) resume = pos;
                pos = target;
            } else {
                if (length > 63 || (expanded += length + 1) > 254) break;
                pos += length;
            }
        }
        throw new IOException("Invalid DNS name");
    }

    static void validate(byte[] wire, boolean response) throws IOException {
        if (wire == null || wire.length < 17 || wire.length > 65535
                || (wire[2] & 0xfa) != (response ? 0x80 : 0)
                || (wire[3] & 0x40) != 0 || word(wire, 4) != 1
                || (!response && (word(wire, 6) != 0 || word(wire, 8) != 0))) {
            throw new IOException("Invalid DNS header");
        }
        int pos = nameEnd(wire, 12) + 4;
        int records = word(wire, 6) + word(wire, 8) + word(wire, 10);
        for (int i = 0; i < records; i++) {
            pos = nameEnd(wire, pos);
            if (pos + 10 > wire.length) throw new IOException("Short DNS record");
            int type = word(wire, pos), clazz = word(wire, pos + 2), length = word(wire, pos + 8);
            pos += 10;
            if (pos + length > wire.length || (clazz == 1 && (
                    (type == 1 && length != 4) || (type == 28 && length != 16)
                    || (type == 5 && nameEnd(wire, pos) != pos + length)))) {
                throw new IOException("Invalid DNS record");
            }
            pos += length;
        }
        if (pos != wire.length) throw new IOException("Invalid DNS length");
    }

    private final class Channel implements Closeable {
        final int route;
        final Endpoint endpoint;
        final Session session;
        volatile boolean ended;
        long lastSuccess;
        long verifiedAt;

        Channel(Endpoint endpoint, int route) {
            this.endpoint = endpoint;
            this.route = route;
            this.session = factory.create(endpoint);
            channels.add(this);
        }

        boolean current() { return !ended && !closed && route == generation; }

        private void check(long deadline) throws IOException {
            if (closed || route!=generation || Thread.currentThread().isInterrupted()) {
                throw new IOException("Stale DNS route");
            }
            if (now() >= deadline) throw new SocketTimeoutException("DNS deadline");
            if (ended) throw new IOException("Closed DNS channel");
        }

        private byte[] exchange(byte[] query, long deadline) throws IOException {
            check(deadline);
            byte[] answer = session.exchange(query, deadline);
            check(deadline);
            validate(answer, true);
            if (!DnsPacket.matches(query, answer)) throw new IOException("Mismatched DNS response");
            return answer;
        }

        // A socket deadline also bounds writes, TLS setup and servers that drip-feed
        // bytes fast enough to evade individual read timeouts. Null is a probe only.
        byte[] verifiedExchange(byte[] query, long deadline) throws IOException {
            check(deadline);
            ScheduledFuture<?> timeout = DEADLINES.schedule(this::close,
                    Math.max(0, deadline - now()), TimeUnit.MILLISECONDS);
            try {
                if (verifiedAt == 0 || now() - verifiedAt >= 60_000) {
                    if (!FamilyTransport.verified(q -> exchange(q, deadline))) {
                        throw new IOException("Family controls failed");
                    }
                    verifiedAt = now();
                }
                byte[] answer = query == null ? null : exchange(query, deadline);
                check(deadline);
                lastSuccess = now();
                return answer;
            } finally {
                timeout.cancel(false);
            }
        }

        @Override public void close() {
            ended = true;
            channels.remove(this);
            session.close();
        }
    }

    boolean prefersHttps() { return preferred.transport == FamilyTransport.DOH; }

    private synchronized boolean remember(Channel channel) {
        if (!channel.current()) return false;
        if (channel.endpoint.transport == FamilyTransport.DOH &&
                (!prefersHttps() || now() >= retryDotAt)) retryDotAt = now() + RETRY_DOT_MS;
        preferred = channel.endpoint;
        return true;
    }

    byte[] resolve(byte[] query) throws IOException {
        return resolve(query, null);
    }

    byte[] resolve(byte[] query, SuggestiveHosts sites) throws IOException {
        validate(query, false);
        if (closed) throw new IOException("Resolver closed");
        if (sites != null) {
            byte[] denied = MultiDns.localDenial(query, sites);
            if (denied != null) return denied;
        }
        return extra == null ? resolvePrimary(query) : extra.resolve(query,this::resolvePrimary);
    }

    boolean multiple() { return extra!=null; }
    boolean onBackup() { return extra!=null && extra.onBackup(); }
    String extraStatus() { return extra==null ? "" : extra.status(); }

    private byte[] resolvePrimary(byte[] query) throws IOException {
        long start = now(), deadline = start + (extra==null ? BUDGET_MS : PRIMARY_WITH_BACKUP_MS);
        boolean lost=false,invalid=false;
        int route = generation;
        boolean retryDot = prefersHttps() && start >= retryDotAt;
        Channel cached = cachedChannel();
        if (cached != null) {
            if (cached.current() && cached.endpoint == preferred && !retryDot &&
                    start - cached.lastSuccess < 15_000) {
                try {
                    return cached.verifiedExchange(query, deadline);
                } catch (IOException stale) {
                    if(connectionFailure(stale))lost=true; else invalid=true;
                    // A carrier change or idle timeout may have ended the TLS session.
                }
            }
            dropCached();
        }
        int first = retryDot ? 0 : preferred.ordinal();
        for (int offset = 0; offset < ROUTES.length; offset++) {
            if (closed || route != generation || now() >= deadline ||
                    Thread.currentThread().isInterrupted()) break;
            Endpoint endpoint = ROUTES[(first + offset) % ROUTES.length];
            Channel channel = new Channel(endpoint, route);
            boolean kept = false;
            try {
                byte[] answer = channel.verifiedExchange(query, deadline);
                if (!remember(channel)) break;
                connections.set(new WeakReference<>(channel));
                kept = true;
                return answer;
            } catch (IOException unavailable) {
                if(connectionFailure(unavailable))lost=true; else invalid=true;
                // Never reuse partial control results on a different session.
            } finally {
                if (!kept) channel.close();
            }
        }
        if(extra!=null && lost && !invalid && !closed && route==generation && !Thread.currentThread().isInterrupted())
            throw new TransportFailure();
        throw new IOException("Encrypted family DNS unavailable");
    }

    FamilyTransport probeTransport() {
        int route = generation;
        long begin = now();
        boolean lost=false,invalid=false;
        for (FamilyTransport protocol : new FamilyTransport[]{FamilyTransport.DOT, FamilyTransport.DOH}) {
            long budget=extra==null ? BUDGET_MS : PRIMARY_WITH_BACKUP_MS;
            long deadline = Math.min(now() + budget, begin + 2 * budget);
            for (Endpoint endpoint : ROUTES) {
                if (closed || route != generation || Thread.currentThread().isInterrupted()) {
                    return FamilyTransport.UNAVAILABLE;
                }
                if (now() >= deadline) break;
                if (endpoint.transport != protocol) continue;
                try (Channel channel = new Channel(endpoint, route)) {
                    channel.verifiedExchange(null, deadline);
                    if (remember(channel)) return protocol;
                } catch (IOException unavailable) {
                    if(connectionFailure(unavailable))lost=true; else invalid=true;
                    // Independent verification on the next endpoint.
                }
            }
        }
        if(extra!=null && lost && !invalid && !closed && route==generation && !Thread.currentThread().isInterrupted()) {
            try {
                extra.qualifyBackup(now()+PRIMARY_WITH_BACKUP_MS);
                if(!closed && route==generation && onBackup())return FamilyTransport.DOH;
            } catch(IOException unavailable) { /* Keep lockdown until a complete route is verified. */ }
        }
        return FamilyTransport.UNAVAILABLE;
    }

    boolean probe() {
        try {
            return probeTransport() != FamilyTransport.UNAVAILABLE;
        } catch (RuntimeException unavailable) {
            return false;
        } finally {
            dropCached();
        }
    }

    private Channel cachedChannel() {
        WeakReference<Channel> cached = connections.get();
        return cached == null ? null : cached.get();
    }

    private void dropCached() {
        Channel channel = cachedChannel();
        if (channel != null) channel.close();
        connections.remove();
    }

    private static void closeSocket(Socket socket) {
        try { socket.close(); } catch (IOException ignored) {}
    }

    void networkChanged() {
        synchronized (this) {
            generation++;
            preferred = Endpoint.DOT4;
        }
        if (extra!=null) extra.reset();
        for (Channel channel : channels) if (!channel.current()) channel.close();
    }

    @Override public void close() {
        closed = true;
        if (extra!=null) extra.close();
        networkChanged();
    }
}
