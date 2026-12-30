package app.sitr.local;

import java.io.Closeable;
import java.io.IOException;
import java.net.IDN;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/**
 * Both secondary providers receive a minimal A question for a veto. Only a verified
 * AdGuard Family session may answer public address lookups during a transport outage.
 */
final class MultiDns implements Closeable {
    interface Factory { FilterResolver.Session open(String host, String address); }
    interface Primary { byte[] resolve(byte[] query) throws IOException; }
    private static final long BUDGET_MS=1850;
    private static long now() { return System.nanoTime()/1_000_000L; }
    private final Factory factory;
    private final Provider cloud, adguard;
    private final AdGuardFallback backup;
    private final LinkedHashMap<String,Long> deniedByPrimary=new LinkedHashMap<>();
    private ScheduledFuture<?> purgeDenials;
    private volatile boolean closed;
    private volatile int generation;
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(10,10,25,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(12),r -> {
                Thread t=new Thread(r,"Sitr-family-check");
                t.setDaemon(true);
                return t;
            });

    MultiDns(Factory factory) {
        this(factory,MultiDns::now);
    }

    MultiDns(Factory factory,java.util.function.LongSupplier leaseClock) {
        this.factory=factory;
        pool.allowCoreThreadTimeOut(true);
        cloud=new Provider("family.cloudflare-dns.com","1.1.1.3","2606:4700:4700::1113",
                "1.0.0.3","2606:4700:4700::1003");
        adguard=new Provider("family.adguard-dns.com","94.140.14.15","2a10:50c0::bad1:ff",
                "94.140.15.16","2a10:50c0::bad2:ff");
        backup=new AdGuardFallback(factory,adguard.host,adguard.addresses,leaseClock);
    }

    private static final class Entry {
        final CompletableFuture<FamilyVerdict> result=new CompletableFuture<>();
        final long expires=now()+30_000;
        final int generation;
        Entry(int token){generation=token;}
    }

    private final class Provider {
        final String host;
        final String[] addresses;
        final LinkedHashMap<String,Entry> cache=new LinkedHashMap<>();
        final Set<FilterResolver.Session> sessions=ConcurrentHashMap.newKeySet();
        final ConcurrentLinkedQueue<FilterResolver.Session> idle=new ConcurrentLinkedQueue<>();
        volatile int first;
        volatile long retryAt, lastReply;

        Provider(String host,String... addresses) {
            this.host=host;
            this.addresses=addresses;
        }

        synchronized CompletableFuture<FamilyVerdict> ask(String key,byte[] request,long deadline,int token) {
            if (closed || token!=generation)return CompletableFuture.completedFuture(FamilyVerdict.UNKNOWN);
            Entry entry=cache.get(key);
            if (entry!=null && entry.generation==token && entry.expires>now()) return entry.result;
            if (retryAt>now())
                return CompletableFuture.completedFuture(FamilyVerdict.UNKNOWN);
            if(cache.size()>=384)cache.remove(cache.keySet().iterator().next());
            final Entry next=new Entry(token);
            cache.put(key,next);
            try {
                pool.execute(()->{
                    FamilyVerdict verdict=FamilyVerdict.UNKNOWN;
                    try { verdict=lookup(request,deadline,token); }
                    catch (RuntimeException ignored) { /* A failed secondary cannot grant access. */ }
                    synchronized (this) {
                        if(closed || token!=generation)verdict=FamilyVerdict.UNKNOWN;
                        if(verdict==FamilyVerdict.UNKNOWN)cache.remove(key,next);
                        next.result.complete(verdict);
                    }
                });
            } catch (RejectedExecutionException busy) {
                cache.remove(key);
                next.result.complete(FamilyVerdict.UNKNOWN);
            }
            return next.result;
        }

        FamilyVerdict lookup(byte[] query,long deadline,int token) {
            int start=first;
            // Reuse authenticated sessions. Retry an idle disconnect and alternate
            // address families within one shared budget, never on the system resolver.
            for(int attempt=0; attempt<3 && now()<deadline; attempt++) {
                if (closed || token!=generation || Thread.currentThread().isInterrupted())break;
                final int index=(start+attempt)%addresses.length;
                FilterResolver.Session saved=idle.poll();
                FilterResolver.Session s=saved!=null ? saved : factory.open(host,addresses[index]);
                sessions.add(s);
                boolean keep=false;
                ScheduledFuture<?> timer=FilterResolver.DEADLINES.schedule(s::close,
                        Math.max(0,deadline-now()),TimeUnit.MILLISECONDS);
                try {
                    if (closed || token!=generation)break;
                    byte[] answer=s.exchange(query,deadline);
                    FilterResolver.validate(answer,true);
                    if(!DnsPacket.matches(query,answer))continue;
                    FamilyVerdict result=FamilyVerdict.classify(query,answer);
                    synchronized(this) {
                        if(closed || token!=generation || now()>=deadline)break;
                        if(saved==null)first=index;
                        lastReply=now();
                        retryAt=0;
                        keep=timer.cancel(false);
                        if(keep)idle.offer(s);
                    }
                    return result;
                } catch(IOException ignored) {
                    if(saved!=null)attempt--;
                } finally {
                    timer.cancel(false);
                    if(!keep){ sessions.remove(s);s.close(); }
                }
            }
            synchronized(this) {
                if(!closed && token==generation && now()-lastReply>2000) {
                    first=(start+1)%addresses.length;
                    retryAt=now()+5000;
                }
            }
            return FamilyVerdict.UNKNOWN;
        }

        synchronized void clear() {
            for(Entry entry:cache.values())entry.result.complete(FamilyVerdict.UNKNOWN);
            cache.clear();
            idle.clear();
            for(FilterResolver.Session session:sessions)session.close();
            sessions.clear();
            first=0;
            lastReply=retryAt=0;
        }

        boolean recent(){return lastReply>0 && now()-lastReply<60_000 && retryAt<=now();}
    }

    String status() {
        if (cloud.recent() && adguard.recent())return I18n.t("استجاب المزوّدان الإضافيان خلال الدقيقة الأخيرة");
        if (cloud.recent())return I18n.t("استجاب Cloudflare فقط من المزوّدين الإضافيين");
        if (adguard.recent())return I18n.t("استجاب AdGuard فقط من المزوّدين الإضافيين");
        return I18n.t("لم يتأكد اتصال المزوّدين الإضافيين مؤخرًا");
    }

    boolean onBackup() { return backup.active(); }

    void qualifyBackup(long deadline) throws IOException {
        int token=generation;
        backup.request(null,deadline,()->!closed && token==generation);
    }

    private synchronized void rememberBlock(String key,int token) {
        if(closed || generation!=token)return;
        if(deniedByPrimary.size()>=384)deniedByPrimary.remove(deniedByPrimary.keySet().iterator().next());
        deniedByPrimary.put(key,now()+30_000);
        if(purgeDenials==null)expireDenials(token);
    }

    // One timer per route, even under load. Drop expired digests when idle too.
    private synchronized void expireDenials(int token) {
        if(closed || generation!=token)return;
        long current=now();
        deniedByPrimary.values().removeIf(end -> end<=current);
        purgeDenials=deniedByPrimary.isEmpty()?null:FilterResolver.DEADLINES.schedule(
                ()->expireDenials(token),java.util.Collections.min(deniedByPrimary.values())-current,
                TimeUnit.MILLISECONDS);
    }

    private synchronized boolean recentlyBlocked(String key) {
        Long expiry=deniedByPrimary.get(key);
        if(expiry!=null && expiry<=now())deniedByPrimary.remove(key);
        return expiry!=null && expiry>now();
    }

    private static String digest(byte[] request) {
        try {
            return new String(MessageDigest.getInstance("SHA-256").digest(request),StandardCharsets.ISO_8859_1);
        } catch(NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static int domainEnd(byte[] raw) {
        int p=12, labels=0;
        while(p<raw.length && raw[p]!=0) {
            int n=raw[p++]&255;
            if(n>63 || p+n>raw.length || p+n>266)return -1;
            for(int i=p;i<p+n;i++) {
                int b=raw[i]&255;
                if(!(b>='0' && b<='9' || b>='a' && b<='z' || b>='A' && b<='Z' || b=='-' || b=='_'))
                    return -1;
            }
            p+=n; labels++;
        }
        return labels<2 || p+5>raw.length || raw[p+3]!=0 || raw[p+4]!=1 ? -1 : p;
    }

    // Keep the DNS token rules in sync with the Windows resolver. Never match
    // incidental substrings, or "sex", "hot" and similar words on their own.
    private static final Pattern EXPLICIT_NAME=Pattern.compile("(^|[.])(nude|naked|sexy)[.]|(^|[.-])(" +
            "p[.-]?o[.-]?r[.-]?n(o|ography|hub|tube|stars?|videos?|pics|hd)?|free-?porn|nudity|nudes|" +
            "(nude|naked|erotic|xxx|sex|sexy|sexy-?hot|hot)-?(girls?|women|models?|photos?|pics|videos?|images?|gallery)|" +
            "xn--(wgbp6c|kgbecv9l|mgbacv9l|kgbecft8o|mgbacft8o|ngbs7dgc?|mgbaj0a2b0g|mgbew5a|ygba1c|9dba6aov|m1abbbg)" +
            ")([.-]|$)");
    private static final Pattern SUPPORT_NAME=Pattern.compile(
            "(^|[.])(anti-?porn|quit-?porn|no-?porn|porn-?(addiction|help|recovery|therapy|treatment|free|blocker))[.][a-z]{2,}$");
    private static final Pattern LOCAL_NAME=Pattern.compile(
            "[.](local|localhost|arpa|lan|internal|home|corp|private|test|invalid|onion)$");
    private static final Pattern PUBLIC_NAME=Pattern.compile("[a-z0-9.-]+[.][a-z][a-z0-9-]+");

    private static boolean skipKeywords(String host) {
        // Do not make the live Cloudflare category check pass by blocking it locally.
        return host.equals("nudity.testcategory.com") || host.endsWith(".edu") || host.endsWith(".gov")
                || host.endsWith(".ac.uk") || host.endsWith(".nhs.uk") || SUPPORT_NAME.matcher(host).find();
    }

    // All IN types, even those that never trigger supplemental DNS checks.
    static byte[] localDenial(byte[] raw, SuggestiveHosts sites) {
        int p=domainEnd(raw);
        if(p<0)return null;
        String domain=host(raw).toLowerCase(Locale.ROOT);
        // DNS service labels such as _https._tcp are not part of the web hostname.
        int service=domain.lastIndexOf('_');
        if(service>=0) {
            int dot=domain.indexOf('.',service);
            if(dot<0)return null;
            domain=domain.substring(dot+1);
        }
        if(sites.blocksDomain(domain))return denied(raw,p+5);
        if(domain.indexOf('.')<0 || LOCAL_NAME.matcher(domain).find() || skipKeywords(domain))return null;
        return EXPLICIT_NAME.matcher(domain).find() ? denied(raw,p+5) : null;
    }

    // Send neither the original ID nor EDNS client information to the additional providers.
    static byte[] domainQuestion(byte[] raw) {
        int p=domainEnd(raw);
        if(p<0)return null;
        int type=((raw[p+1]&255)<<8)|(raw[p+2]&255);
        if(type!=1 && type!=28 && type!=64 && type!=65 && type!=255)return null;
        byte[] out=new byte[p+5];
        out[2]=out[5]=out[p+2]=out[p+4]=1;
        for(int i=12;i<p;i++)out[i]=(byte)(raw[i]>='A' && raw[i]<='Z' ? raw[i]+32 : raw[i]);
        return out;
    }

    private static String host(byte[] question) {
        StringBuilder name=new StringBuilder();
        for(int p=12; question[p]!=0;) {
            int n=question[p++]&255;
            if(name.length()>0)name.append('.');
            name.append(new String(question,p,n,StandardCharsets.US_ASCII));
            p+=n;
        }
        return name.toString();
    }

    private static byte[] denied(byte[] original,int length) {
        byte[] out=Arrays.copyOf(original,length);
        out[2]=(byte)(0x80|(original[2]&1));
        out[3]=(byte)(0x83|(original[3]&16));
        Arrays.fill(out,6,12,(byte)0);
        return out;
    }

    private static boolean blocks(CompletableFuture<FamilyVerdict> a,CompletableFuture<FamilyVerdict> b,
                                  long deadline) throws IOException {
        try {
            if(CompletableFuture.anyOf(a,b).get(Math.max(0,deadline-now()),TimeUnit.MILLISECONDS)==FamilyVerdict.BLOCK)
                return true;
            return a.get(Math.max(0,deadline-now()),TimeUnit.MILLISECONDS)==FamilyVerdict.BLOCK ||
                    b.get(Math.max(0,deadline-now()),TimeUnit.MILLISECONDS)==FamilyVerdict.BLOCK;
        } catch (TimeoutException | ExecutionException | CancellationException unavailable) {
            return false;
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            throw new IOException("Lookup interrupted");
        }
    }

    byte[] resolve(byte[] raw,Primary primary) throws IOException {
        final int token=generation;
        if(closed)throw new IOException("Resolver closed");
        byte[] answer=check(raw,primary,token);
        if(closed || generation!=token)throw new IOException("Stale resolver");
        return answer;
    }

    private byte[] check(byte[] raw,Primary primary,int token) throws IOException {
        byte[] q=domainQuestion(raw);
        if(q==null)return primary.resolve(raw);
        String domain=host(q);
        if(LOCAL_NAME.matcher(domain).find() || !PUBLIC_NAME.matcher(domain).matches())return primary.resolve(raw);
        if(!skipKeywords(domain) && (EXPLICIT_NAME.matcher(domain).find() ||
                SearchTerms.blocked(IDN.toUnicode(domain).toLowerCase(Locale.ROOT))))
            return denied(raw,q.length);
        String key=digest(q);
        long start=now(),deadline=start+BUDGET_MS;
        CompletableFuture<FamilyVerdict> a=cloud.ask(key,q,deadline,token);
        CompletableFuture<FamilyVerdict> b=adguard.ask(key,q,deadline,token);
        if(!backup.active()) {
            backup.discardExpired();
            try {
                byte[] answer=primary.resolve(raw);
                if(answer==null || answer.length<12)throw new IOException("Primary unavailable");
                int rcode=answer[3]&15;
                if(rcode==3 || rcode==5 || FamilyVerdict.classify(raw,answer)==FamilyVerdict.BLOCK) {
                    rememberBlock(key,token);
                    return answer;
                }
                return blocks(a,b,deadline) ? denied(raw,q.length) : answer;
            } catch(FilterResolver.TransportFailure outage) {
                // Only an exhausted transport can enter this branch. Never retry
                // an answer, failed controls or an invalid TLS/DNS response elsewhere.
            }
        }
        if(recentlyBlocked(key) || blocks(a,b,deadline))return denied(raw,q.length);
        int type=raw[q.length-3]&255;
        boolean canary=domain.equals("badexample.com");
        byte[] request=null;
        if(!canary && (type==1 || type==28)) {
            request=q.clone();
            request[q.length-3]=(byte)type;
        }
        byte[] answer=backup.request(request,start+5000,()->!closed && token==generation);
        if(canary || recentlyBlocked(key))return denied(raw,q.length);
        if(request==null) {
            // Do not forward HTTPS/SVCB or ANY records with alternative address hints.
            byte[] empty=denied(raw,q.length);
            empty[3]&=(byte)0xf0;
            return empty;
        }
        if(FamilyVerdict.classify(request,answer)==FamilyVerdict.BLOCK)return denied(raw,q.length);
        NetworkProbe.Answer verdict=NetworkProbe.adGuardAnswer(domain,type,answer);
        if(verdict==NetworkProbe.Answer.ABSENT || verdict==NetworkProbe.Answer.FAMILY_SINK)
            return denied(raw,q.length);
        if(verdict==NetworkProbe.Answer.ERROR || verdict==NetworkProbe.Answer.MIXED
                || (domain.equals("www.google.com") && verdict!=NetworkProbe.Answer.STRICT)
                || (domain.equals("www.youtube.com") && verdict!=NetworkProbe.Answer.MODERATE)) {
            backup.reset();
            throw new IOException("Unsafe fallback response");
        }
        byte[] restored=answer.clone();
        restored[0]=raw[0]; restored[1]=raw[1];
        System.arraycopy(raw,12,restored,12,q.length-12);
        return restored;
    }

    synchronized void reset() {
        generation++;
        backup.reset();
        deniedByPrimary.clear();
        if(purgeDenials!=null)purgeDenials.cancel(false);
        purgeDenials=null;
        cloud.clear();
        adguard.clear();
    }

    @Override public void close() {
        closed=true;
        reset();
        pool.shutdownNow();
    }
}
