package app.sitr.local;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.provider.Settings;
import java.security.MessageDigest;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Only a salted verifier is retained. No recovery codes, cloud accounts or plaintext PINs. */
final class PinStore {
    private static final Object LOCK = new Object();
    private static final int ROUNDS = 600_000;
    private static final int MIN_STRENGTH = 2;  // Existing numeric credentials stay valid.
    private static final int STRENGTH = 3;
    private static final int LENGTH = 12;
    // Avoid ambiguous handwritten pairs (0/O, 1/I/L).
    private static final String ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
    private static final long MAX_DELAY = 300_000L;
    static final long CHANGE_WINDOW_MS = 180_000L;
    static final String CHANGE_EXPIRED = "انتهى إذن التغيير. أدخل رمزك الحالي من جديد.";
    static final String RULES = "تعذّر اعتماد هذا الرمز. ألغِ العملية واطلب رمزًا عشوائيًا جديدًا.";
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Context context;
    private final SharedPreferences prefs;

    PinStore(Context app) {
        context = app.getApplicationContext();
        prefs = app.getSharedPreferences("sitr_credentials", Context.MODE_PRIVATE);
    }

    boolean exists() {
        return prefs.contains("hash") || prefs.contains("salt");
    }

    /** Old verifiers remain usable for authentication, never for automatic lock escalation. */
    boolean readyForSetup() {
        if (!exists() || needsUpgrade()) return false;
        try {
            return Base64.getDecoder().decode(prefs.getString("salt","")).length==24
                    && Base64.getDecoder().decode(prefs.getString("hash","")).length==32;
        } catch (IllegalArgumentException | ClassCastException malformed) { return false; }
    }

    boolean needsUpgrade() {
        return exists() && prefs.getInt("strength", 0) < MIN_STRENGTH;
    }

    static char canonical(char c) {
        if (c >= 'a' && c <= 'z') return (char) (c - 'a' + 'A');
        int digit = Character.digit(c, 10);
        return digit < 0 ? c : (char) ('0' + digit);
    }

    // Legacy numeric credentials were 8–16 digits. New codes always have 12 characters.
    static char[] normalize(CharSequence input) {
        if (input.length() < 8 || input.length() > 16) return new char[0];
        char[] value = new char[input.length()];
        for (int i = 0; i < input.length(); ++i) {
            char c = canonical(input.charAt(i));
            if (!(c >= '0' && c <= '9') && !(value.length == LENGTH && c >= 'A' && c <= 'Z')) {
                Arrays.fill(value, '\0');
                return new char[0];
            }
            value[i] = c;
        }
        return value;
    }

    /** Rejection sampling keeps every allowed code equally likely. */
    static char[] generate() {
        char[] value = new char[LENGTH];
        do {
            for (int i = 0; i < value.length; i++) value[i] = ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length()));
        } while (!isStrong(value));
        return value;
    }

    /** Only for creation and replacement. Never apply new rules to existing credentials. */
    static boolean isStrong(char[] pin) {
        if (pin == null || pin.length != LENGTH) return false;
        int[] counts = new int[ALPHABET.length()];
        int digits = 0, distinct = 0, repeated = 1, run = 1, lastStep = 0;
        boolean mirrored = true, pairs = pin.length % 2 == 0;
        for (int i = 0; i < pin.length; i++) {
            int index = ALPHABET.indexOf(pin[i]);
            if (index < 0) return false;
            if (pin[i] <= '9') digits++;
            if (++counts[index] == 1) distinct++;
            if (counts[index] * 2 >= pin.length) return false;
            if (pin[i] != pin[pin.length - 1 - i]) mirrored = false;
            if ((i & 1) == 1 && pin[i] != pin[i - 1]) pairs = false;
            if (i == 0) continue;
            int step = pin[i] - pin[i - 1];
            repeated = step == 0 ? repeated + 1 : 1;
            run = i > 1 && step == lastStep ? run + 1 : 2;
            if (repeated >= 4 || run >= 5) return false;
            lastStep = step;
        }
        if (digits < 2 || digits > LENGTH - 2 || distinct < 5 || mirrored || pairs) return false;
        for (int period = 1; period <= pin.length / 2; period++) {
            int i = period;
            while (i < pin.length && pin[i] == pin[i - period]) i++;
            if (i == pin.length) return false;
        }
        return true;
    }

    private static byte[] derive(char[] pin, byte[] salt) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(pin, salt, ROUNDS, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
    }

    void create(char[] pin) throws GeneralSecurityException {
        synchronized (LOCK) {
            if (exists()) throw new IllegalStateException(I18n.t("لديك رمز محفوظ. اختر «تغيير رمز الحماية» لتعديله."));
            if (!isStrong(pin)) throw new IllegalStateException(I18n.t(RULES));
            writeVerifier(pin, null);
        }
    }

    // Only a successful current-code check can issue a short-lived, non-persistent change.
    Change beginChange(char[] current) throws GeneralSecurityException {
        synchronized (LOCK) {
            authenticate(current);
            return new Change();
        }
    }

    final class Change {
        private final String salt = prefs.getString("salt", null);
        private final String hash = prefs.getString("hash", null);
        private final long deadline = SystemClock.elapsedRealtime() + CHANGE_WINDOW_MS;
        private volatile boolean cancelled;
        private boolean consumed;

        private Change() {}

        void cancel() { cancelled = true; }

        private void checkActive() {
            if (cancelled || SystemClock.elapsedRealtime() >= deadline
                    || !salt.equals(prefs.getString("salt", null))
                    || !hash.equals(prefs.getString("hash", null))) {
                throw new IllegalStateException(I18n.t(CHANGE_EXPIRED));
            }
        }

        void save(char[] replacement) throws GeneralSecurityException {
            synchronized (LOCK) {
                if (consumed) throw new IllegalStateException(I18n.t(CHANGE_EXPIRED));
                consumed = true;
                checkActive();
                if (!isStrong(replacement)) throw new IllegalStateException(I18n.t(RULES));
                if (matchesStoredPin(replacement)) {
                    throw new IllegalStateException(I18n.t("تطابق الرمزان. ألغِ العملية واطلب رمزًا جديدًا."));
                }
                writeVerifier(replacement, this);
            }
        }
    }

    void verify(char[] pin) throws GeneralSecurityException {
        synchronized (LOCK) {
            authenticate(pin);
            if (!clearFailures().commit()) throw new IllegalStateException(I18n.t("تعذّر تحديث عدد المحاولات. أعد المحاولة."));
        }
    }

    private SharedPreferences.Editor clearFailures() {
        return prefs.edit().remove("attempts").remove("retry").remove("elapsed_deadline").remove("boot");
    }

    // Change the salt, verifier, version and retry state together. No intermediate reset.
    private void writeVerifier(char[] pin, Change change) throws GeneralSecurityException {
        byte[] salt = new byte[24];
        RANDOM.nextBytes(salt);
        byte[] verifier = derive(pin, salt);
        try {
            // The dialog may have closed while deriving the new verifier.
            if (change != null) change.checkActive();
            if (!clearFailures().putString("salt", Base64.getEncoder().encodeToString(salt))
                    .putString("hash", Base64.getEncoder().encodeToString(verifier))
                    .putInt("strength", STRENGTH).commit()) {
                throw new IllegalStateException(I18n.t("تعذّر حفظ الرمز. أعد المحاولة."));
            }
        } finally {
            Arrays.fill(verifier, (byte) 0);
        }
    }

    private int boot() {
        try {
            return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        } catch (SecurityException unavailable) {
            return -1;
        }
    }

    /** Call from the authentication worker. Never use a wall-clock change as an unlock. */
    int retrySeconds() {
        synchronized (LOCK) {
            long now = SystemClock.elapsedRealtime();
            long wall = System.currentTimeMillis();
            long elapsedDeadline = prefs.getLong("elapsed_deadline", 0);
            long remaining = prefs.getLong("retry", 0) - wall;
            if (elapsedDeadline == 0 && remaining <= 0) return 0;
            int boot = boot();
            if (elapsedDeadline > 0 && boot == prefs.getInt("boot", -2)
                    && elapsedDeadline <= now + MAX_DELAY) {
                remaining = elapsedDeadline - now;
            } else if (remaining > MAX_DELAY || (remaining > 0 && elapsedDeadline > 0)) {
                // Re-anchor after reboot or an implausible legacy timestamp. The wait is finite.
                remaining = Math.min(remaining, MAX_DELAY);
                if (!prefs.edit().putLong("elapsed_deadline", now + remaining).putInt("boot", boot)
                        .putLong("retry", wall + remaining).commit()) {
                    throw new IllegalStateException(I18n.t("تعذّر تحديث مهلة الانتظار. حاول لاحقًا."));
                }
            }
            return (int) ((Math.max(0L, remaining) + 999) / 1000);
        }
    }

    private boolean matchesStoredPin(char[] pin) throws GeneralSecurityException {
        byte[] salt, expected;
        try {
            salt = Base64.getDecoder().decode(prefs.getString("salt", ""));
            expected = Base64.getDecoder().decode(prefs.getString("hash", ""));
        } catch (IllegalArgumentException | ClassCastException invalid) {
            throw new IllegalStateException(I18n.t("تعذّرت قراءة رمز الحماية."), invalid);
        }
        if (salt.length != 24 || expected.length != 32) throw new IllegalStateException(I18n.t("تعذّرت قراءة رمز الحماية."));
        byte[] actual = derive(pin, salt);
        boolean correct = MessageDigest.isEqual(actual, expected);
        Arrays.fill(actual, (byte) 0);
        Arrays.fill(expected, (byte) 0);
        return correct;
    }

    private void authenticate(char[] pin) throws GeneralSecurityException {
        if (!exists()) throw new IllegalStateException(I18n.t("أنشئ رمز الحماية أولًا."));
        int delaySeconds = retrySeconds();
        if (delaySeconds > 0) throw new IllegalStateException(I18n.t("أعد المحاولة بعد ") + delaySeconds + I18n.t(" ثانية."));
        if (matchesStoredPin(pin)) return;
        int failures = Math.min(9, Math.max(0, prefs.getInt("attempts", 0))) + 1;
        long delay = failures < 4 ? 0 : Math.min(MAX_DELAY, 5_000L << (failures - 4));
        if (!prefs.edit().putInt("attempts", failures)
                .putLong("retry", System.currentTimeMillis() + delay)
                .putLong("elapsed_deadline", SystemClock.elapsedRealtime() + delay)
                .putInt("boot", boot()).commit()) {
            throw new IllegalStateException(I18n.t("تعذّر حفظ عدد المحاولات."));
        }
        throw new IllegalStateException(I18n.t("الرمز غير صحيح.") + (delay > 0 ? I18n.t(" أعد المحاولة بعد ") + (delay/1000) + I18n.t(" ثانية.") : I18n.t(" راجع الرمز وحاول مرة أخرى.")));
    }
}
