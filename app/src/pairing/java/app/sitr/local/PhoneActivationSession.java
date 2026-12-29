package app.sitr.local;

import android.app.admin.DevicePolicyManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.SystemClock;
import android.os.UserManager;

import io.github.muntashirakon.adb.AbsAdbConnectionManager;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Date;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.security.auth.x500.X500Principal;

/** Single-use pairing for the phone beta and isolated emulator tests. No arbitrary hosts or commands. */
class PhoneActivationSession {
    private static final String LOOPBACK = "127.0.0.1";
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean consumed = new AtomicBoolean();
    private volatile Client client;
    private volatile long readyAt = -1;

    private volatile String failure = "";
    String failure() { return failure; }

    enum Check { READY, VERSION, UNSUPPORTED, USER, RESTRICTED, MANAGED, UNVERIFIED }

    static boolean eligible(Context context) {
        return check(context) == Check.READY;
    }

    static Check check(Context context) {
        if (Build.VERSION.SDK_INT < 34 || Build.VERSION.SDK_INT > 36) return Check.VERSION;
        try {
            UserManager users = context.getSystemService(UserManager.class);
            DevicePolicyManager policy = context.getSystemService(DevicePolicyManager.class);
            if (users == null || policy == null) return Check.UNVERIFIED;
            if (!ConnectionActivity.supportsWireless(context)
                    || !context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_DEVICE_ADMIN))
                return Check.UNSUPPORTED;
            if (!users.isSystemUser() || users.getUserProfiles().size() != 1 || users.isManagedProfile())
                return Check.USER;
            if (ConnectionActivity.blocker(context) != 0) return Check.RESTRICTED;
            EnrollmentIdentity.Manager manager = EnrollmentIdentity.manager(context);
            if (manager == EnrollmentIdentity.Manager.UNVERIFIED) return Check.UNVERIFIED;
            if (manager != EnrollmentIdentity.Manager.NO_VISIBLE_OWNER) return Check.MANAGED;
            // manager() checked device ownership. An active admin alone is not an owner.
            // A different app can also own the current profile even if just one is visible.
            var admins = policy.getActiveAdmins();
            if (admins != null) for (var admin : admins) {
                if (policy.isProfileOwnerApp(admin.getPackageName())) return Check.MANAGED;
            }
            return Check.READY;
        } catch (RuntimeException unavailable) { return Check.UNVERIFIED; }
    }

    boolean pair(int connectPort, int pairingPort, String code) throws Exception {
        if (closed.get() || !started.compareAndSet(false, true)
                || connectPort < 1024 || connectPort > 65535 || pairingPort < 1024
                || pairingPort > 65535 || pairingPort == connectPort
                || code == null || !code.matches("[0-9]{6}")) return false;
        failure = "تعذّر الاقتران. افتح نافذة «الاقتران باستخدام رمز» وتحقّق من منفذ الاقتران والرمز.";
        Client local = new Client();
        client = local;
        if (closed.get()) { local.close(); return false; }
        if (!local.pair(LOOPBACK, pairingPort, code) || closed.get()) return false;
        failure = "نجح الاقتران وتعذّر الاتصال. تحقّق من منفذ الاتصال في الصفحة الرئيسية للتصحيح اللاسلكي.";
        if (!local.connect(LOOPBACK, connectPort) || closed.get()) return false;
        failure = "";
        readyAt = SystemClock.elapsedRealtime();
        return true;
    }

    boolean enroll(Context context) throws Exception {
        long age = SystemClock.elapsedRealtime() - readyAt;
        Client local = client;
        if (readyAt < 0 || age < 0 || age > 120_000 || local == null || closed.get()
                || !consumed.compareAndSet(false, true) || !eligible(context)
                || !local.isConnected() || closed.get()) return false;
        // Only this fixed request, after separate consent. Android enforces eligibility.
        // The shell stream can stay open after the system has already applied the change.
        // Discard its output and close the entire one-shot connection off the UI thread.
        try {
            local.openStream("shell:dpm set-device-owner --user 0 app.sitr.local/.AdminReceiver");
        } catch (java.io.IOException disconnected) {
            // Only the system policy and the installed signer can confirm a handoff.
        }
        long until = SystemClock.elapsedRealtime() + 12_000;
        while (!closed.get() && SystemClock.elapsedRealtime() < until) {
            if (Enrollment.verifiedOwner(context)) return true;
            Thread.sleep(300);
        }
        return !closed.get() && Enrollment.verifiedOwner(context);
    }

    void close() {
        if (!closed.compareAndSet(false, true)) return;
        readyAt = -1;
        Client local = client;
        client = null;
        if (local != null) try { local.close(); } catch (Exception ignored) { }
    }

    private static final class Client extends AbsAdbConnectionManager {
        private final KeyPair key;
        private final X509Certificate certificate;

        Client() throws Exception {
            setApi(Build.VERSION.SDK_INT);
            setHostAddress(LOOPBACK);
            setTimeout(8, TimeUnit.SECONDS);
            setThrowOnUnauthorised(true);
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            key = generator.generateKeyPair();
            X500Principal name = new X500Principal("CN=Sitr Setup");
            long now = System.currentTimeMillis();
            certificate = new JcaX509CertificateConverter().getCertificate(
                    new JcaX509v3CertificateBuilder(name, BigInteger.valueOf(now),
                            new Date(now - 60_000), new Date(now + 300_000), name,
                            key.getPublic()).build(
                            new JcaContentSignerBuilder("SHA256withRSA").build(key.getPrivate())));
        }
        @Override protected PrivateKey getPrivateKey() { return key.getPrivate(); }
        @Override protected X509Certificate getCertificate() { return certificate; }
        @Override protected String getDeviceName() { return "Sitr-Setup"; }
    }
}
