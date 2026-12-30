package app.sitr.local;

import org.junit.Assume;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLHandshakeException;

import static org.junit.Assert.*;

public class AdGuardFallbackTest {
    private static final String GUARD="family.adguard-dns.com";
    private static final String CONTROL="exampleadultsite.com";

    private static FilterResolver.Session session(FamilyTransport.Exchange responder) {
        return new FilterResolver.Session() {
            public byte[] exchange(byte[] q,long deadline) throws IOException { return responder.ask(q); }
            public void close() {}
        };
    }

    private static byte[] ask(String name,int type) throws IOException {
        return FamilyTransport.question(name,type,0x2122);
    }

    private static byte[] offline(byte[] q) throws IOException {
        throw new SocketTimeoutException("unreachable");
    }

    private static byte[] reply(byte[] q,String ip) throws IOException {
        byte[] header=q.clone();
        header[2]=(byte)0x81;
        header[3]=(byte)0x80;
        if(ip==null)return header;
        header[7]=1;
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        DataOutputStream data=new DataOutputStream(out);
        data.write(header);
        data.writeShort(0xc00c);
        data.writeShort(q[q.length-3]&255);
        data.writeShort(1);
        data.writeInt(10);
        byte[] address=InetAddress.getByName(ip).getAddress();
        data.writeShort(address.length);
        data.write(address);
        return out.toByteArray();
    }

    private static boolean is(byte[] q,String name,int type) throws IOException {
        return DnsPacket.matches(q,reply(FamilyTransport.question(name,type,
                (q[0]&255)*256+(q[1]&255)),null));
    }

    private static byte[] family(byte[] q) throws IOException {
        boolean v6=q[q.length-3]==28;
        if(is(q,CONTROL,1))return reply(q,"94.140.14.35");
        if(is(q,CONTROL,28))return reply(q,null);
        if(is(q,"www.google.com",v6?28:1))return reply(q,v6?"2001:4860:4802:32::78":"216.239.38.120");
        if(is(q,"www.youtube.com",v6?28:1))return reply(q,v6?"2001:4860:4802:32::77":"216.239.38.119");
        return reply(q,v6?"2606:4700:10::6814:179a":"104.20.23.154");
    }

    private static byte[] clean(byte[] q) throws IOException {
        if(is(q,"badexample.com",1) || is(q,"badexample.com",28)) {
            byte[] r=reply(q,null);
            r[3]|=3;
            return r;
        }
        return family(q);
    }

    private static FilterResolver resolver(FamilyTransport.Exchange primary,FamilyTransport.Exchange fallback) {
        return new FilterResolver(endpoint->session(primary),FamilyTransport.DOT,
                new MultiDns((host,ip)->session(GUARD.equals(host)?fallback:AdGuardFallbackTest::family)));
    }

    @Test public void liveAdGuardFamilyWhenRequested() throws Exception {
        Assume.assumeTrue("1".equals(System.getenv("SITR_LIVE_FAMILY")));
        try(FilterResolver dns=new FilterResolver(e->session(AdGuardFallbackTest::offline),FamilyTransport.DOT,
                new MultiDns((host,ip)->GUARD.equals(host)
                        ? FilterResolver.supplemental(host,ip,null,socket->true)
                        : session(AdGuardFallbackTest::offline)))) {
            assertEquals(FamilyTransport.DOH,dns.probeTransport());
            assertTrue(dns.onBackup());
            for(NetworkProbe.Test t:NetworkProbe.Test.values()) {
                byte[] q=ask(t.host,t.type);
                byte[] answer=dns.resolve(q);
                assertTrue(DnsPacket.matches(q,answer));
                assertEquals(t.name(),switch(t) {
                    case CONTROL4,CONTROL6 -> NetworkProbe.Answer.ADDRESS;
                    case BLOCK4,BLOCK6 -> NetworkProbe.Answer.ABSENT;
                    case GOOGLE4, GOOGLE6 -> NetworkProbe.Answer.STRICT;
                    case YOUTUBE, YOUTUBE6 -> NetworkProbe.Answer.MODERATE;
                }, NetworkProbe.parse(t,answer,answer[3]&15));
            }
        }
    }

    @Test public void noFallbackWithoutApprovalOrAfterProtocolOrControlFailure() throws Exception {
        byte[] q=ask("www.example.org",1);
        try(FilterResolver single=new FilterResolver(e->session(AdGuardFallbackTest::offline),FamilyTransport.DOT)) {
            assertEquals(FamilyTransport.UNAVAILABLE,single.probeTransport());
            assertThrows(IOException.class,()->single.resolve(q));
        }
        for(FamilyTransport.Exchange broken:new FamilyTransport.Exchange[]{
                query -> {throw new SSLHandshakeException("untrusted");},
                query -> {throw new IOException("bad frame");},
                query -> reply(query,null),
                query -> new byte[]{0,1,2},
                query -> is(query,"www.google.com",1)?reply(query,"104.20.23.154"):clean(query)}) {
            try(FilterResolver dns=resolver(broken,AdGuardFallbackTest::family)) {
                assertEquals(FamilyTransport.UNAVAILABLE,dns.probeTransport());
                assertThrows(IOException.class,()->dns.resolve(q));
                assertFalse(dns.onBackup());
            }
        }
    }

    @Test public void everyAlternateControlIsMandatoryAndNeverSuppliedFromLocalRules() throws Exception {
        for(NetworkProbe.Test missing:NetworkProbe.Test.values()) {
            AtomicInteger forwarded=new AtomicInteger();
            String name=(missing==NetworkProbe.Test.BLOCK4 || missing==NetworkProbe.Test.BLOCK6)?CONTROL:missing.host;
            try(FilterResolver dns=resolver(AdGuardFallbackTest::offline,q->{
                if(is(q,"safe.example.org",28))forwarded.incrementAndGet();
                if(is(q,name,missing.type))return reply(q,missing==NetworkProbe.Test.BLOCK6?"2001:4860:4860::8888":null);
                return family(q);
            })) {
                assertThrows(missing.name(),IOException.class,()->dns.resolve(ask("safe.example.org",28)));
                assertFalse(dns.onBackup());
                assertEquals(0,forwarded.get());
            }
        }
    }

    @Test public void anyPrimaryAnswerPreventsRetryAndRecentRefusalsSurviveOutage() throws Exception {
        AtomicBoolean failed=new AtomicBoolean();
        AtomicInteger attempts=new AtomicInteger();
        try(FilterResolver dns=resolver(q->{
            if(failed.get())return offline(q);
            if(q[0]!=0x21)return clean(q);
            byte[] r=reply(q,null);
            r[3]|=is(q,"refused.example.org",1)?5:is(q,"absent.example.org",1)?3:2;
            return r;
        },q->{
            if(is(q,CONTROL,1))attempts.incrementAndGet();
            return family(q);
        })) {
            assertEquals(5,dns.resolve(ask("refused.example.org",1))[3]&15);
            assertEquals(3,dns.resolve(ask("absent.example.org",1))[3]&15);
            assertEquals(2,dns.resolve(ask("retry.example.org",1))[3]&15);
            assertEquals(0,attempts.get());
            failed.set(true);
            assertEquals(0,dns.resolve(ask("open.example.org",1))[3]&15);
            assertTrue(dns.onBackup());
            assertEquals(3,dns.resolve(ask("refused.example.org",28))[3]&15);
            assertEquals(3,dns.resolve(ask("absent.example.org",1))[3]&15);
            assertEquals(1,attempts.get());
            dns.networkChanged();
            assertFalse(dns.onBackup());
            assertEquals(0,dns.resolve(ask("absent.example.org",1))[3]&15);
            assertEquals(2,attempts.get());
        }
    }

    @Test public void newNetworkStartsVerifiedThenRechecksPrimaryAndRespectsCloudflare() throws Exception {
        var clock=new java.util.concurrent.atomic.AtomicLong(100);
        AtomicInteger attempts=new AtomicInteger();
        AtomicBoolean online=new AtomicBoolean();
        var multi=new MultiDns((host,ip)->session(q->{
            if(!GUARD.equals(host) && is(q,"blocked.example.org",1))return reply(q,"0.0.0.0");
            return family(q);
        }),clock::get);
        try(FilterResolver dns=new FilterResolver(e->session(q->{
            attempts.incrementAndGet();
            return online.get()?clean(q):offline(q);
        }),FamilyTransport.DOT,multi)) {
            assertEquals(FamilyTransport.DOH,dns.probeTransport());
            assertTrue(dns.onBackup());
            int before=attempts.get();
            online.set(true);
            assertEquals(3,dns.resolve(ask("badexample.com",28))[3]&15);
            assertEquals(3,dns.resolve(ask("blocked.example.org",1))[3]&15);
            assertEquals(before,attempts.get());
            clock.addAndGet(30_001);
            byte[] q=ask("open.example.org",1);
            assertArrayEquals(clean(q),dns.resolve(q));
            assertFalse(dns.onBackup());
            assertTrue(attempts.get()>before);
        }
    }

    @Test public void onlyAddressesGoToAlternateWithoutEdnsFlagsOrId() throws Exception {
        AtomicInteger addresses=new AtomicInteger();
        AtomicBoolean leaked=new AtomicBoolean();
        try(FilterResolver dns=resolver(AdGuardFallbackTest::offline,q->{
            if(q[0]!=0 || q[1]!=0 || q[2]!=1 || q[3]!=0 || q[11]!=0)leaked.set(true);
            if(is(q,"images.example.org",28))addresses.incrementAndGet();
            return family(q);
        })) {
            byte[] plain=ask("ImAgEs.example.org",28);
            byte[] extended=Arrays.copyOf(plain,plain.length+11);
            extended[3]=16;
            extended[11]=1;
            extended[plain.length+2]=41;
            extended[plain.length+3]=4;
            byte[] received=dns.resolve(extended);
            assertTrue(DnsPacket.matches(extended,received));
            assertEquals(1,addresses.get());
            assertFalse(leaked.get());
            for(int type:new int[]{64,65,255}) {
                byte[] request=ask("www.google.com",type);
                byte[] empty=dns.resolve(request);
                assertTrue(DnsPacket.matches(request,empty));
                assertEquals(request.length,empty.length);
                assertEquals(0,empty[3]&15);
            }
            for(String name:new String[]{"single","box.local","host.internal","_sip._tcp.example.org","10.0.0.1"})
                assertThrows(IOException.class,()->dns.resolve(ask(name,1)));
            assertThrows(IOException.class,()->dns.resolve(ask("example.org",16)));
        }
    }

    @Test public void aChangedSearchMappingStopsTheAlternateEvenDuringItsLease() throws Exception {
        AtomicInteger youtube6=new AtomicInteger();
        try(FilterResolver dns=resolver(AdGuardFallbackTest::offline,q->{
            if(is(q,"www.youtube.com",28) && youtube6.incrementAndGet()>1)
                return reply(q,"2001:4860:4860::8888");
            return family(q);
        })) {
            assertEquals(FamilyTransport.DOH,dns.probeTransport());
            assertThrows(IOException.class,()->dns.resolve(ask("www.youtube.com",28)));
            assertFalse(dns.onBackup());
        }
    }

    @Test(timeout=6000) public void simultaneousQuestionsShareOneQualification() throws Exception {
        AtomicInteger checks=new AtomicInteger();
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        try(FilterResolver dns=resolver(AdGuardFallbackTest::offline,q->{
            if(is(q,CONTROL,1)) {
                checks.incrementAndGet();
                entered.countDown();
                try {release.await(2,TimeUnit.SECONDS);}
                catch(InterruptedException ex){throw new IOException(ex);}
            }
            return family(q);
        })) {
            var tasks=new java.util.ArrayList<FutureTask<byte[]>>();
            for(int i=0;i<4;i++) {
                byte[] packet=ask("page"+i+".example.org",1);
                FutureTask<byte[]> item=new FutureTask<>(()->dns.resolve(packet));
                tasks.add(item);
                new Thread(item).start();
            }
            assertTrue(entered.await(2,TimeUnit.SECONDS));
            release.countDown();
            for(var task:tasks)assertEquals(0,task.get(3,TimeUnit.SECONDS)[3]&15);
            assertEquals(1,checks.get());
        } finally {release.countDown();}
    }

    @Test public void handoffInvalidatesInFlightAlternateAndCannotQualifyOldRoute() throws Exception {
        FilterResolver[] reference=new FilterResolver[1];
        try(FilterResolver dns=resolver(AdGuardFallbackTest::offline,q->{
            if(is(q,CONTROL,28))reference[0].networkChanged();
            return family(q);
        })) {
            reference[0]=dns;
            assertEquals(FamilyTransport.UNAVAILABLE,dns.probeTransport());
            assertFalse(dns.onBackup());
            assertThrows(IOException.class,()->dns.resolve(ask("example.org",1)));
            assertFalse(dns.onBackup());
        }
    }
}
