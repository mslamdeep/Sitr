package app.sitr.local;

import java.io.IOException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** One short-lived, independently verified DoH session per opted-in network. */
final class AdGuardFallback {
    private static final long LEASE_MS=30_000;
    private static final String TEST="exampleadultsite.com";
    private final MultiDns.Factory factory;
    private final String host;
    private final String[] addresses;
    private final LongSupplier clock;
    private final ReentrantLock serial=new ReentrantLock();
    private volatile FilterResolver.Session session;
    private volatile long expires, retryAt;
    private int next;

    AdGuardFallback(MultiDns.Factory factory,String host,String[] addresses,LongSupplier clock) {
        this.factory=factory;
        this.host=host;
        this.addresses=addresses;
        this.clock=clock;
    }

    private static long now() { return System.nanoTime()/1_000_000L; }
    boolean active() { return session!=null && clock.getAsLong()<expires; }

    synchronized void discardExpired() {
        if(expires!=0 && !active())reset();
    }

    // Called without waiting for the exchange lock. Closing the socket unblocks a stale route.
    synchronized void reset() {
        FilterResolver.Session old=session;
        session=null;
        expires=retryAt=0;
        if(old!=null)old.close();
    }

    private static void check(BooleanSupplier current,long deadline) throws IOException {
        if(!current.getAsBoolean() || Thread.currentThread().isInterrupted() || now()>=deadline)
            throw new IOException("Expired fallback route");
    }

    private static byte[] exchange(FilterResolver.Session channel,byte[] query,long deadline,
                                   BooleanSupplier current) throws IOException {
        check(current,deadline);
        byte[] reply=channel.exchange(query,deadline);
        check(current,deadline);
        FilterResolver.validate(reply,true);
        if(!DnsPacket.matches(query,reply))throw new IOException("Unrelated family response");
        return reply;
    }

    // Neither CleanBrowsing's canary nor the local deny list can qualify another provider.
    private static void verify(FilterResolver.Session channel,long deadline,BooleanSupplier current) throws IOException {
        for(NetworkProbe.Test test:NetworkProbe.Test.values()) {
            String name=switch(test) {
                case BLOCK4, BLOCK6 -> TEST;
                default -> test.host;
            };
            NetworkProbe.Answer expected=switch(test) {
                case CONTROL4, CONTROL6 -> NetworkProbe.Answer.ADDRESS;
                case BLOCK4 -> NetworkProbe.Answer.FAMILY_SINK;
                case BLOCK6 -> NetworkProbe.Answer.EMPTY;
                case GOOGLE4, GOOGLE6 -> NetworkProbe.Answer.STRICT;
                case YOUTUBE, YOUTUBE6 -> NetworkProbe.Answer.MODERATE;
            };
            byte[] question=FamilyTransport.question(name,test.type,0);
            byte[] reply=exchange(channel,question,deadline,current);
            if(NetworkProbe.adGuardAnswer(name,test.type,reply)!=expected
                    || (test==NetworkProbe.Test.BLOCK6 && (reply[6]!=0 || reply[7]!=0))
                    || (expected==NetworkProbe.Answer.ADDRESS &&
                        FamilyVerdict.classify(question,reply)!=FamilyVerdict.CLEAR))
                throw new IOException("AdGuard Family controls failed");
        }
    }

    // A null question verifies a route without sending a user's domain.
    byte[] request(byte[] query,long deadline,BooleanSupplier current) throws IOException {
        try {
            if(!serial.tryLock(Math.max(0,deadline-now()),TimeUnit.MILLISECONDS))
                throw new IOException("Family fallback busy");
        } catch(InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted fallback",stopped);
        }
        try {
            check(current,deadline);
            if(now()<retryAt)throw new IOException("Fallback paused");
            if(!active())reset();
            for(int i=0;i<addresses.length;i++) {
                FilterResolver.Session channel;
                boolean qualify;
                synchronized(this) {
                    check(current,deadline);
                    qualify=session==null;
                    if(qualify)session=factory.open(host,addresses[next]);
                    channel=session;
                }
                ScheduledFuture<?> timer=FilterResolver.DEADLINES.schedule(channel::close,
                        Math.max(0,deadline-now()),TimeUnit.MILLISECONDS);
                try {
                    if(qualify)verify(channel,deadline,current);
                    byte[] result=query==null ? null : exchange(channel,query,deadline,current);
                    synchronized(this) {
                        check(current,deadline);
                        if(session!=channel || !timer.cancel(false))throw new IOException("Expired family session");
                        if(qualify)expires=clock.getAsLong()+LEASE_MS;
                    }
                    return result;
                } catch(IOException failed) {
                    reset();
                    check(current,deadline);
                    next=(next+1)%addresses.length;
                    if(!FilterResolver.connectionFailure(failed) || i==addresses.length-1) {
                        retryAt=now()+5_000;
                        throw failed;
                    }
                } finally {
                    timer.cancel(false);
                }
            }
            throw new IOException("No family endpoint");
        } finally {
            serial.unlock();
        }
    }
}
