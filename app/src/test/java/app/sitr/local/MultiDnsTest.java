package app.sitr.local;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.IDN;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** All exchanges, including primary answers and stalled sessions, stay in memory. */
public class MultiDnsTest {
    private static final String CLOUD = "family.cloudflare-dns.com", ADGUARD = "family.adguard-dns.com";
    private static final int NORMAL = 0x5db8d822, SAFE_SEARCH = 0xd8ef2678, ADGUARD_DENY = 0x5e8c0e23;

    private static byte[] question(String name, int type) {
        ByteBuffer b = ByteBuffer.allocate(512);
        b.putShort((short)0x7654).putShort((short)0x0100).putShort((short)1).position(12);
        for (String label : name.split("\\.")) {
            byte[] raw = label.getBytes(StandardCharsets.US_ASCII);
            b.put((byte)raw.length).put(raw);
        }
        b.put((byte)0).putShort((short)type).putShort((short)1);
        return Arrays.copyOf(b.array(), b.position());
    }

    private static byte[] empty(byte[] q, int rcode) {
        byte[] response = q.clone();
        response[2] = (byte)0x81;
        response[3] = (byte)(0x80 | rcode);
        return response;
    }

    private static byte[] address(byte[] q, int ip) {
        ByteBuffer answer = ByteBuffer.allocate(q.length + 16);
        answer.put(empty(q, 0)).putShort(6, (short)1).putInt(0xc00c0001)
                .putShort((short)1).putInt(30).putShort((short)4).putInt(ip);
        return answer.array();
    }

    private interface Exchange { byte[] ask(String host, byte[] q) throws IOException; }

    @Test public void dedicatedSourcesNeverReachProvidersInEitherVpnMode() throws Exception {
        SuggestiveHosts sites = SuggestiveHosts.read(new ByteArrayInputStream(
                "block microbikini.co\ncontext unsplash.com\n".getBytes(StandardCharsets.US_ASCII)));
        for (boolean multiple : new boolean[]{false, true}) {
            AtomicInteger supplemental = new AtomicInteger();
            MultiDns extra = multiple ? resolver((host, q) -> {
                supplemental.incrementAndGet();
                return address(q, NORMAL);
            }) : null;
            try (FilterResolver filter = new FilterResolver(endpoint -> {
                throw new AssertionError("Local denial opened a primary session");
            }, FamilyTransport.DOT, extra)) {
                for (String host : new String[]{"microbikini.co", "x.CDN.MicroBikini.CO", "_https._tcp.microbikini.co",
                        "NUDITY.example", "cdn.my-Nude-Pics.example", "_https._tcp.nakedphotos.example",
                        "NUDE.example", "media.naked.example", "photos.Sexy.example",
                        "sexy-hot-girls.example", "new.porn-tube.example", "p.o.r.n.example",
                        "pornvideos.example", "www."+IDN.toASCII("إباحي")+".example", IDN.toASCII("عري")+".example"}) {
                    for (int type : new int[]{1, 28, 64, 65, 255, 16}) {
                        byte[] plain = question(host, type);
                        plain[3] = 16;
                        byte[] raw = Arrays.copyOf(plain, plain.length + 11);
                        raw[11] = 1;
                        ByteBuffer.wrap(raw, plain.length, 11).put((byte)0).putShort((short)41)
                                .putShort((short)1232).putInt(0).putShort((short)0);
                        byte[] expected = empty(plain, 3);
                        expected[3] |= 16;
                        assertArrayEquals(expected, filter.resolve(raw, sites));
                    }
                }
                assertEquals(0, supplemental.get());
            }
        }
        for (String host : new String[]{"unsplash.com", "images.unsplash.com",
                "notmicrobikini.co", "microbikini.co.example.org", "www.magnific.com", "hot.example",
                "sex.example", "essex.example", "compornament.example", "nude-lipstick.example",
                "the-naked-eye.example", "sexy-brand.example", "www.porn-recovery.org", "anti-porn.example", "porn.school.edu",
                "nudity.nhs.uk", "nudity.testcategory.com", "nudity.lan", "nudes.local", "porn.internal",
                "porn.test", "porn.invalid", "_porn._tcp.example.org"}) {
            assertNull(host, MultiDns.localDenial(question(host, 1), sites));
        }
    }

    @Test public void encryptedProvidersWhenRequested() throws Exception {
        org.junit.Assume.assumeTrue("1".equals(System.getenv("SITR_LIVE_FAMILY")));
        Set<String> reached=ConcurrentHashMap.newKeySet();
        try (FilterResolver primary=new FilterResolver(socket->true);
             MultiDns dns=new MultiDns((host,ip)->{
                 FilterResolver.Session session=FilterResolver.supplemental(host,ip,null,socket->true);
                 return new FilterResolver.Session() {
                     public byte[] exchange(byte[] q,long deadline) throws IOException {
                         byte[] reply=session.exchange(q,deadline);
                         if(FamilyVerdict.classify(q,reply)!=FamilyVerdict.UNKNOWN)reached.add(host);
                         return reply;
                     }
                     public void close(){session.close();}
                 };
             })) {
            byte[] q=question("example.org",1);
            assertEquals(FamilyVerdict.CLEAR,FamilyVerdict.classify(q,dns.resolve(q,primary::resolve)));
            assertEquals(Set.of(CLOUD,ADGUARD),reached);
            // Safe synthetic Cloudflare category test. No web page is loaded.
            byte[] check=question("nudity.testcategory.com",28);
            assertEquals(3,dns.resolve(check,raw->empty(raw,0))[3]&15);
            for(NetworkProbe.Test test:new NetworkProbe.Test[]{NetworkProbe.Test.GOOGLE4,NetworkProbe.Test.GOOGLE6}) {
                byte[] raw=question(test.host,test.type);
                byte[] answer=dns.resolve(raw,primary::resolve);
                assertEquals(NetworkProbe.Answer.STRICT,NetworkProbe.parse(test,answer,answer[3]&15));
            }
        }
    }

    private static MultiDns resolver(Exchange exchange) {
        return new MultiDns((host, ip) -> new FilterResolver.Session() {
            @Override public byte[] exchange(byte[] query, long deadline) throws IOException {
                return exchange.ask(host, query);
            }
            @Override public void close() {}
        });
    }

    private static boolean await(CountDownLatch latch) throws IOException {
        try { return latch.await(4, TimeUnit.SECONDS); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    @Test public void bothChecksOverlapPrimaryButOnlyPrimarySuppliesAddressesOrNxDomain() throws Exception {
        CountDownLatch entered = new CountDownLatch(2), release = new CountDownLatch(1);
        Set<String> providers = ConcurrentHashMap.newKeySet();
        byte[] google = question("www.google.com", 1);
        byte[] safe = address(google, SAFE_SEARCH);
        try (MultiDns dns = resolver((host, q) -> {
            if (providers.add(host)) entered.countDown();
            if (!await(release)) throw new IOException();
            return address(q, NORMAL);
        })) {
            assertArrayEquals(safe, dns.resolve(google, q -> {
                try { assertTrue("Both providers must start before the primary finishes", await(entered)); }
                finally { release.countDown(); }
                return safe;
            }));
            assertEquals(Set.of(CLOUD, ADGUARD), providers);
            byte[] bad = question("blocked.example", 1);
            byte[] negative = empty(bad, 3);
            negative[3] |= 0x20;
            assertArrayEquals(negative, dns.resolve(bad, q -> negative));
            assertArrayEquals(empty(bad, 2), dns.resolve(bad, q -> empty(q, 2)));
        }
    }

    @Test public void eitherProviderMayVetoWithoutReturningItsOwnAddressOrLeakingEdns() throws Exception {
        for (String blocker : new String[]{CLOUD, ADGUARD}) {
            byte[] plain = question("MiXeD.Example", 65);
            plain[3] = 16;
            byte[] withEdns = Arrays.copyOf(plain, plain.length + 17);
            withEdns[11] = 1;
            ByteBuffer.wrap(withEdns, plain.length, 17).put((byte)0).putShort((short)41).putShort((short)1232)
                    .putInt(0).putShort((short)6).putShort((short)12).putShort((short)2).putShort((short)0);
            byte[] expected = question("mixed.example", 1);
            expected[0] = expected[1] = 0;
            AtomicBoolean leaked = new AtomicBoolean();
            try (MultiDns dns = resolver((host, q) -> {
                if (!Arrays.equals(expected, q)) leaked.set(true);
                return address(q, host.equals(blocker) ? (host.equals(CLOUD) ? 0 : ADGUARD_DENY) : NORMAL);
            })) {
                byte[] response = dns.resolve(withEdns, q -> empty(plain, 0));
                assertFalse(leaked.get());
                assertTrue(DnsPacket.matches(withEdns, response));
                assertEquals(plain.length, response.length);
                assertEquals(0x93, response[3] & 255);
                assertArrayEquals(new byte[6], Arrays.copyOfRange(response, 6, 12));
            }
        }
    }

    @Test public void aVetoCannotReplaceAnExistingAuthenticatedNegativeAnswer() throws Exception {
        byte[] query = question("blocked.example", 1);
        byte[] negative = empty(query, 3);
        negative[3] |= 0x20;
        try (MultiDns dns = resolver((host, q) -> address(q, 0))) {
            assertArrayEquals(negative, dns.resolve(query, q -> negative));
        }
    }

    @Test(timeout = 5000) public void aReadyVetoDoesNotWaitForTheOtherProviderToTimeOut() throws Exception {
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        try (MultiDns dns = resolver((host, q) -> {
            if (host.equals(CLOUD)) {
                started.countDown();
                await(release);
                throw new IOException("offline");
            }
            return address(q, ADGUARD_DENY);
        })) {
            byte[] query = question("blocked.example", 1);
            long start = System.nanoTime();
            try {
                assertArrayEquals(empty(query, 3), dns.resolve(query, raw -> {
                    assertTrue(await(started));
                    return address(raw, NORMAL);
                }));
                assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1500);
            } finally { release.countDown(); }
        }
    }

    @Test public void shareOnlyTheSecondaryDecisionAcrossTypesAndDiscardItOnHandoff() throws Exception {
        AtomicInteger lookups = new AtomicInteger(), primary = new AtomicInteger();
        AtomicBoolean wrongQuestion = new AtomicBoolean();
        byte[] expected = question("example.org", 1);
        expected[0] = expected[1] = 0;
        try (MultiDns dns = resolver((host, q) -> {
            lookups.incrementAndGet();
            if (!Arrays.equals(expected, q)) wrongQuestion.set(true);
            return address(q, NORMAL);
        })) {
            for (int type : new int[]{1, 28, 65, 64, 255}) {
                byte[] q = question(type == 1 ? "Example.ORG" : "example.org", type);
                q[0] = (byte)type;
                assertArrayEquals(empty(q, 0), dns.resolve(q, raw -> {
                    primary.incrementAndGet();
                    return empty(raw, 0);
                }));
            }
            assertEquals(5, primary.get());
            assertEquals(2, lookups.get());
            assertFalse(wrongQuestion.get());
            dns.reset();
            dns.resolve(expected, raw -> address(raw, NORMAL));
            assertEquals(4, lookups.get());
        }
    }

    @Test public void failedOrUnrelatedSecondariesCannotOverrideThePrimary() throws Exception {
        byte[] request = question("safe.example", 1);
        byte[] allowed = address(request, SAFE_SEARCH);
        for (Exchange broken : new Exchange[]{
                (host, q) -> { throw new IOException("offline"); },
                (host, q) -> empty(q, 3),
                (host, q) -> empty(q, 2),
                (host, q) -> new byte[]{1, 2, 3},
                (host, q) -> address(question("different.example", 1), 0)}) {
            try (MultiDns dns = resolver(broken)) {
                assertArrayEquals(allowed, dns.resolve(request, q -> allowed));
            }
        }
        try (MultiDns dns = resolver((host, q) -> address(q, NORMAL))) {
            IOException failure = new IOException("primary failed");
            assertSame(failure, assertThrows(IOException.class,
                    () -> dns.resolve(request, q -> { throw failure; })));
        }
    }

    @Test public void privateNamesAndUnrelatedRequestsStayWithThePrimary() throws Exception {
        AtomicInteger sent = new AtomicInteger();
        try (MultiDns dns = resolver((host, q) -> {
            sent.incrementAndGet();
            return address(q, 0);
        })) {
            for (String name : new String[]{"printer", "printer.LOCAL", "host.lan", "host.localhost",
                    "router.internal", "10.in-addr.arpa", "a.home.arpa", "porn.test", "nudes.invalid"}) {
                byte[] q = question(name, 1);
                assertArrayEquals(address(q, NORMAL), dns.resolve(q, raw -> address(raw, NORMAL)));
            }
            for (int type : new int[]{2, 5, 12, 15, 16, 33, 48}) {
                byte[] q = question("example.org", type);
                assertArrayEquals(empty(q, 0), dns.resolve(q, raw -> empty(raw, 0)));
            }
            assertEquals(0, sent.get());
        }
    }

    @Test public void localRulesMatchWholeDomainTokensAndDecodedIdnBeforeAnyLookup() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        try (MultiDns dns = resolver((host, q) -> {
            calls.incrementAndGet();
            return address(q, NORMAL);
        })) {
            for (String name : new String[]{"PoRn.example", "p.o.r.n.example", IDN.toASCII("إباحي") + ".example"}) {
                byte[] q = question(name, 28);
                assertArrayEquals(empty(q, 3), dns.resolve(q, raw -> {
                    calls.incrementAndGet();
                    return empty(raw, 0);
                }));
            }
            assertEquals(0, calls.get());
            for (String name : new String[]{"compornament.example", "www.porn-recovery.org", "porn.school.edu",
                    "nudity.testcategory.com", "anti-porn.example", "nude-lipstick.example"}) {
                byte[] innocent = question(name, 1);
                assertArrayEquals(name,address(innocent, NORMAL), dns.resolve(innocent, raw -> address(raw, NORMAL)));
            }
        }
    }

    private static MultiDns stalled(CountDownLatch entered, CountDownLatch closed) {
        return new MultiDns((host, ip) -> new FilterResolver.Session() {
            final CountDownLatch stop = new CountDownLatch(1);
            @Override public byte[] exchange(byte[] q, long deadline) throws IOException {
                entered.countDown();
                await(stop);
                throw new IOException("offline");
            }
            @Override public synchronized void close() {
                if (stop.getCount() == 0) return;
                stop.countDown();
                closed.countDown();
            }
        });
    }

    @Test(timeout = 8000) public void boundedSecondaryWaitClosesBlockedExchanges() throws Exception {
        CountDownLatch entered = new CountDownLatch(2), closed = new CountDownLatch(2);
        byte[] query = question("example.org", 1);
        try (MultiDns dns = stalled(entered, closed)) {
            long start = System.nanoTime();
            assertArrayEquals(address(query, NORMAL), dns.resolve(query, raw -> address(raw, NORMAL)));
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 3500);
            assertEquals(0, entered.getCount());
            assertTrue(await(closed));
        }
    }

    @Test(timeout = 8000) public void closingOrChangingNetworkInvalidatesInFlightResults() throws Exception {
        try (MultiDns dns = resolver((host, q) -> address(q, NORMAL))) {
            for (byte[] query : new byte[][]{question("host.local", 1), question("example.org", 16)}) {
                assertThrows(IOException.class, () -> dns.resolve(query, raw -> {
                    dns.reset();
                    return empty(raw, 0);
                }));
            }
        }
        for (boolean close : new boolean[]{false, true}) {
            CountDownLatch entered = new CountDownLatch(2), closed = new CountDownLatch(2);
            byte[] q = question("example.org", 1);
            try (MultiDns dns = stalled(entered, closed)) {
                assertThrows(IOException.class, () -> dns.resolve(q, raw -> {
                    assertTrue(await(entered));
                    if (close) dns.close(); else dns.reset();
                    return address(raw, NORMAL);
                }));
                assertTrue(await(closed));
                if (close) assertThrows(IOException.class, () -> dns.resolve(q, raw -> address(raw, NORMAL)));
            }
        }
    }
}
