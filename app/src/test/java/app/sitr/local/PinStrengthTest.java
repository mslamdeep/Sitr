package app.sitr.local;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import android.text.method.PasswordTransformationMethod;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowSystemClock;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class PinStrengthTest {
    // Synthetic test values only. The old record was produced using the version 1 format.
    private static final String LEGACY = "02947618";
    private static final String NEW = "8K3V7J2D9R5A";
    private static final String NEXT = "W7K2NH5E3Q8P";
    private Context app;
    private PinStore pins;
    private SharedPreferences prefs;

    @Before public void startClean() {
        app = RuntimeEnvironment.getApplication();
        prefs = app.getSharedPreferences("sitr_credentials", Context.MODE_PRIVATE);
        assertTrue(prefs.edit().clear().commit());
        pins = new PinStore(app);
    }

    private void legacy() {
        assertTrue(prefs.edit()
                .putString("salt", "AAECAwQFBgcICQoLDA0ODxAREhMUFRYX")
                .putString("hash", "yDBLRIztQe1K/t+fm9GXJQ/SUNXVyQXJBOtEjeOZIb8=").commit());
    }

    @Test public void generatedCodesAreIndependentStrongAndNotAutomaticallySaved() {
        char[] first = PinStore.generate();
        try {
            assertEquals(12, first.length);
            assertTrue(PinStore.isStrong(first));
            boolean varied = false;
            for (int i = 0; i < 512; i++) {
                char[] next = PinStore.generate();
                try {
                    assertNotSame(first, next);
                    assertEquals(12, next.length);
                    assertTrue(PinStore.isStrong(next));
                    int numeric = 0;
                    for (char c : next) {
                        assertTrue("23456789ABCDEFGHJKMNPQRSTUVWXYZ".indexOf(c) >= 0);
                        if (c >= '2' && c <= '9') numeric++;
                    }
                    assertTrue(numeric >= 2 && numeric <= 10);
                    varied |= !Arrays.equals(first, next);
                } finally {
                    Arrays.fill(next, '\0');
                }
            }
            assertTrue(varied);
            assertTrue(prefs.getAll().isEmpty());
        } finally {
            Arrays.fill(first, '\0');
        }
    }

    @Test public void rejectsShortWeakAndPredictableNewPins() {
        for (String weak : new String[]{LEGACY, "041962583", "1234567890", "0987654321",
                "222222222222", "0294702947", "123456789032", "0123432101", "1122334455",
                "0212121212", "7069555558", "1357913579", "9621001269", "0294761853x",
                "14259876301234567", "029476185309", "HPRWKTDCZNBX", "8K3V7J2D9R5",
                "8K3V7J2D9R5A2", "8K3V7J2D9R5!", "8K3V7J2D9R5I", "8K3V7J8K3V7J"}) {
            assertFalse(PinStore.isStrong(weak.toCharArray()));
            assertThrows(IllegalStateException.class, () -> pins.create(weak.toCharArray()));
        }
        assertTrue(prefs.getAll().isEmpty());
        assertTrue(PinStore.isStrong(PinStore.normalize("٨k٣v٧j٢d٩r٥a")));
        assertTrue(PinStore.isStrong(PinStore.normalize("۸K۳V۷J۲D۹R۵A")));
        assertFalse(PinStore.isStrong("6739148502936704".toCharArray()));
    }

    @Test public void readingLegacyPinDoesNotUpgradeItOrReplaceItsSalt() throws Exception {
        legacy();
        Map<String, ?> before = prefs.getAll();
        assertTrue(pins.needsUpgrade());
        pins.verify(LEGACY.toCharArray());
        assertTrue(new PinStore(app).needsUpgrade());
        assertEquals(before, prefs.getAll());
        assertThrows(IllegalStateException.class, () -> pins.beginChange(LEGACY.toCharArray()).save("0123456789".toCharArray()));
        assertEquals(before, prefs.getAll());
        pins.beginChange(LEGACY.toCharArray()).save(NEW.toCharArray());
        assertFalse(pins.needsUpgrade());
        assertNotEquals(before.get("salt"), prefs.getString("salt", null));
        assertNotEquals(before.get("hash"), prefs.getString("hash", null));
        assertFalse(prefs.getAll().toString().contains(NEW));
        assertThrows(IllegalStateException.class, () -> pins.verify(LEGACY.toCharArray()));
        new PinStore(app).verify(NEW.toCharArray());
    }

    @Test public void changingRequiresTheCurrentPinAndRejectsReuse() throws Exception {
        pins.create(NEW.toCharArray());
        String original = prefs.getString("hash", null);
        assertThrows(IllegalStateException.class, () -> pins.beginChange(NEW.toCharArray()).save(NEW.toCharArray()));
        assertThrows(IllegalStateException.class, () -> pins.beginChange("87654321".toCharArray()));
        assertEquals(1, prefs.getInt("attempts", 0));
        assertEquals(original, prefs.getString("hash", null));
        pins.beginChange(NEW.toCharArray()).save(NEXT.toCharArray());
        assertFalse(prefs.contains("attempts"));
        assertFalse(prefs.contains("retry"));
        pins.verify(NEXT.toCharArray());
    }

    @Test public void throttleAppliesToVerificationAndReplacementWithoutPermanentLockout() throws Exception {
        legacy();
        assertTrue(prefs.edit().putInt("attempts", 3).commit());
        assertThrows(IllegalStateException.class, () -> pins.beginChange("87654321".toCharArray()));
        assertEquals(4, prefs.getInt("attempts", 0));
        assertTrue(pins.retrySeconds() > 0);
        // Simulate moving the wall clock ahead without advancing elapsed time.
        assertTrue(prefs.edit().putLong("retry", System.currentTimeMillis() - 1000).commit());
        PinStore reopened = new PinStore(app);
        assertThrows(IllegalStateException.class, () -> reopened.verify(LEGACY.toCharArray()));
        assertThrows(IllegalStateException.class, () -> reopened.beginChange(LEGACY.toCharArray()));
        assertEquals(4, prefs.getInt("attempts", 0));
        ShadowSystemClock.advanceBy(6, TimeUnit.SECONDS);
        assertEquals(0, reopened.retrySeconds());
        reopened.verify(LEGACY.toCharArray());
        assertFalse(prefs.contains("elapsed_deadline"));
    }

    @Test public void implausibleLegacyDeadlineIsBoundedAndDoesNotKeepExtending() throws Exception {
        legacy();
        assertTrue(prefs.edit().putInt("attempts", 10)
                .putLong("retry", System.currentTimeMillis() + TimeUnit.DAYS.toMillis(1)).commit());
        assertEquals(300, pins.retrySeconds());
        ShadowSystemClock.advanceBy(301, TimeUnit.SECONDS);
        new PinStore(app).verify(LEGACY.toCharArray());
        assertFalse(prefs.contains("retry"));
    }

    @Test @Config(sdk = {29, 34, 36}, qualifiers = "ar-night")
    public void legacyMaximumRequiresCurrentPinAndConfirmationFromPaper() throws Exception {
        legacy();
        AtomicInteger successes = new AtomicInteger();
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            AlertDialog gate = prompt(host.get(), PinDialog.Mode.MAX, successes);
            AlertDialog dialog = authorizeChange(gate, "٠٢٩٤٧٦١٨");
            try (Paper paper = new Paper(dialog, 1)) {
                paper.acknowledge();
                assertTrue(pins.needsUpgrade());
                assertEquals(0, successes.get());
                paper.submitMismatch();
                assertNotNull(paper.inputs.get(0).getError());
                assertTrue(pins.needsUpgrade());
                assertEquals(0, successes.get());
                paper.confirmInArabic();
                awaitSuccess(successes);
                assertFalse(dialog.isShowing());
                assertFalse(pins.needsUpgrade());
                for (EditText field : paper.inputs) assertEquals(0, field.length());
                paper.verifySaved(pins, prefs);
            }
        }
    }

    @Test @Config(sdk = {29, 34, 35, 36}, qualifiers = "ar")
    public void changingToGeneratedPinStillAuthenticatesTheCurrentPin() throws Exception {
        pins.create(NEW.toCharArray());
        String original = prefs.getString("hash", null);
        AtomicInteger successes = new AtomicInteger();
        try (var host = Robolectric.buildActivity(Activity.class).setup()) {
            AlertDialog gate = prompt(host.get(), PinDialog.Mode.CHANGE, successes);
            assertTrue(views(gate, PaperCodeView.class).isEmpty());
            gate.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertNotNull(views(gate, EditText.class).get(0).getError());
            submitCurrent(gate, NEXT);
            assertTrue(gate.isShowing());
            assertSame(gate, ShadowAlertDialog.getLatestAlertDialog());
            assertTrue(views(gate, PaperCodeView.class).isEmpty());
            assertEquals(1, prefs.getInt("attempts", 0));
            assertEquals(original, prefs.getString("hash", null));
            assertEquals(0, successes.get());
            AlertDialog accepted = authorizeChange(gate, "٨k٣v٧j٢d٩r٥a");
            try (Paper paper = new Paper(accepted, 1)) {
                paper.acknowledge();
                assertEquals(1, prefs.getInt("attempts", 0));
                assertEquals(original, prefs.getString("hash", null));
                paper.submitMismatch();
                assertNotNull(paper.inputs.get(0).getError());
                assertEquals(1, prefs.getInt("attempts", 0));
                assertEquals(original, prefs.getString("hash", null));
                paper.confirmInArabic();
                awaitSuccess(successes);
                assertFalse(accepted.isShowing());
                assertFalse(prefs.contains("attempts"));
                assertNotEquals(original, prefs.getString("hash", null));
                paper.verifySaved(pins, prefs);
                assertThrows(IllegalStateException.class, () -> pins.verify(NEW.toCharArray()));
            }
        }
    }

    @Test public void approvalExpiresIsSingleUseAndCannotReplaceAnotherVersion() throws Exception {
        pins.create(NEW.toCharArray());
        Map<String, ?> original = prefs.getAll();
        PinStore.Change expired = pins.beginChange(NEW.toCharArray());
        ShadowSystemClock.advanceBy(PinStore.CHANGE_WINDOW_MS, TimeUnit.MILLISECONDS);
        assertThrows(IllegalStateException.class, () -> expired.save(NEXT.toCharArray()));
        PinStore.Change cancelled = pins.beginChange(NEW.toCharArray());
        cancelled.cancel();
        assertThrows(IllegalStateException.class, () -> cancelled.save(NEXT.toCharArray()));
        PinStore.Change stale = pins.beginChange(NEW.toCharArray());
        PinStore.Change accepted = new PinStore(app).beginChange(NEW.toCharArray());
        assertEquals(original, prefs.getAll());
        accepted.save(NEXT.toCharArray());
        assertThrows(IllegalStateException.class, () -> stale.save(NEW.toCharArray()));
        assertThrows(IllegalStateException.class, () -> accepted.save(NEW.toCharArray()));
        pins.verify(NEXT.toCharArray());
    }

    @Test @Config(sdk = {29, 36}, qualifiers = "ar-night")
    public void cancellationTimeoutAndBackgroundRequireFreshVerification() throws Exception {
        pins.create(NEW.toCharArray());
        AtomicInteger successes = new AtomicInteger();
        Map<String, ?> original = prefs.getAll();
        try (var host = Robolectric.buildActivity(Activity.class).setup()) {
            PinDialog.show(host.get(), PinDialog.Mode.CREATE, successes::incrementAndGet);
            shadowOf(Looper.getMainLooper()).idle();
            assertFalse(PinDialog.showing());
            for (int step = 0; step < 3; step++) {
                AlertDialog gate = prompt(host.get(), PinDialog.Mode.CHANGE, successes);
                AlertDialog dialog = authorizeChange(gate, NEW);
                try (Paper paper = new Paper(dialog, 1)) {
                    if (step == 0) dialog.cancel();
                    if (step == 1) {
                        paper.acknowledge();
                        host.pause();
                        host.resume();
                    }
                    if (step == 2) {
                        shadowOf(Looper.getMainLooper()).idleFor(PinStore.CHANGE_WINDOW_MS + 1, TimeUnit.MILLISECONDS);
                    }
                    shadowOf(Looper.getMainLooper()).idle();
                    paper.assertErased();
                    assertFalse(PinDialog.showing());
                    assertEquals(original, prefs.getAll());
                    assertEquals(0, successes.get());
                }
            }
            pins.verify(NEW.toCharArray());
        }
    }

    @Test @Config(sdk = {29, 34, 36})
    public void dismissAndBackgroundEraseTheDisplayedArrayAndDoNotSave() throws Exception {
        AtomicInteger successes = new AtomicInteger();
        try (var host = Robolectric.buildActivity(Activity.class).setup()) {
            AlertDialog canceled = prompt(host.get(), PinDialog.Mode.CREATE, successes);
            try (Paper paper = new Paper(canceled, 1)) {
                canceled.cancel();
                shadowOf(Looper.getMainLooper()).idle();
                paper.assertErased();
            }
            AlertDialog paused = prompt(host.get(), PinDialog.Mode.CREATE, successes);
            try (Paper paper = new Paper(paused, 1)) {
                host.pause();
                shadowOf(Looper.getMainLooper()).idle();
                paper.assertErased();
                host.resume();
                shadowOf(Looper.getMainLooper()).idle();
                assertFalse(paused.isShowing());
            }
            AlertDialog entry = prompt(host.get(), PinDialog.Mode.CREATE, successes);
            try (Paper paper = new Paper(entry, 1)) {
                paper.acknowledge();
                paper.inputs.get(0).setText(NEW);
                host.pause();
                shadowOf(Looper.getMainLooper()).idle();
                assertFalse(entry.isShowing());
                assertEquals(0, paper.inputs.get(0).length());
                paper.assertErased();
                host.resume();
            }
            assertEquals(0, successes.get());
            assertTrue(prefs.getAll().isEmpty());
        }
    }

    @Test public void validStrongPinStillRequiresExplicitConfirmationForMaximum() throws Exception {
        pins.create(NEW.toCharArray());
        AtomicInteger successes = new AtomicInteger();
        try (ActivityController<Activity> host = Robolectric.buildActivity(Activity.class).setup()) {
            AlertDialog dialog = prompt(host.get(), PinDialog.Mode.MAX, successes);
            assertTrue(views(dialog, PaperCodeView.class).isEmpty());
            List<EditText> inputs = views(dialog, EditText.class);
            assertEquals(1, inputs.size());
            inputs.get(0).setText(NEW);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertEquals(0, successes.get());
            assertTrue(dialog.isShowing());
            dialog.cancel();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(0, inputs.get(0).length());
            AlertDialog normal = prompt(host.get(), PinDialog.Mode.VERIFY, successes);
            assertTrue(views(normal, PaperCodeView.class).isEmpty());
            assertTrue(views(normal, CheckBox.class).isEmpty());
            views(normal, EditText.class).get(0).setText(NEW);
            normal.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            awaitSuccess(successes);
        }
    }

    // The simulated paper exists only inside tests. Never put generated digits in assertion messages.
    static final class Paper implements AutoCloseable {
        private final AlertDialog dialog;
        private final PaperCodeView display;
        private final char[] displayed, copy;
        final List<EditText> inputs;

        Paper(AlertDialog dialog, int expectedFields) throws ReflectiveOperationException {
            this.dialog = dialog;
            List<PaperCodeView> displays = views(dialog, PaperCodeView.class);
            assertEquals(1, displays.size());
            display = displays.get(0);
            assertTrue(display.isShown());
            assertFalse(display.isSaveEnabled());
            assertFalse(display.isLongClickable());
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, display.getImportantForAutofill());
            Field digits = PaperCodeView.class.getDeclaredField("code");
            digits.setAccessible(true);
            displayed = (char[]) digits.get(display);
            assertEquals(12, displayed.length);
            assertTrue(PinStore.isStrong(displayed));
            inputs = views(dialog, EditText.class);
            assertEquals(expectedFields, inputs.size());
            for (EditText field : inputs) {
                assertFalse(field.isShown());
                assertEquals(0, field.length());
                assertFalse(field.isSaveEnabled());
                assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, field.getImportantForAutofill());
                assertTrue(field.getTransformationMethod() instanceof PasswordTransformationMethod);
            }
            copy = displayed.clone();
        }

        private void assertNoPlaintext(CharSequence text) {
            if (text == null || text.length() < copy.length) return;
            // Check grouped and localized characters without constructing a String from the code.
            for (int start = 0; start <= text.length() - copy.length; start++) {
                if (PinStore.canonical(text.charAt(start)) != copy[0]) continue;
                int matched = 0;
                for (int i = start; i < text.length(); i++) {
                    char c = PinStore.canonical(text.charAt(i));
                    if (Character.isWhitespace(c)) continue;
                    if (c != copy[matched]) break;
                    if (++matched == copy.length) fail("Generated code exposed in plain text");
                }
            }
        }

        void acknowledge() {
            assertTrue(views(dialog, TextView.class).stream()
                    .anyMatch(v -> "نصيحة لحماية نفسك".contentEquals(v.getText())));
            assertTrue(views(dialog, TextView.class).stream().anyMatch(v -> PinDialog.TIP.contentEquals(v.getText())));
            for (View view : views(dialog, View.class)) {
                assertNoPlaintext(view.getContentDescription());
                if (view instanceof TextView text) {
                    assertNoPlaintext(text.getText());
                    assertNoPlaintext(text.getHint());
                }
            }
            CheckBox saved = views(dialog, CheckBox.class).get(0);
            assertEquals("لقد حفظت رمز الحماية في مكان آمن", saved.getText().toString());
            assertTrue(saved.isShown());
            assertFalse(saved.isChecked());
            assertFalse(saved.isSaveEnabled());
            if (dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled()) submit();
            assertTrue(dialog.isShowing());
            assertTrue(display.isShown());
            assertTrue(Arrays.equals(displayed, copy));
            for (EditText field : inputs) assertFalse(field.isShown());
            saved.setChecked(true);
            submit();
            assertTrue(dialog.isShowing());
            assertFalse(saved.isShown());
            assertErased();
            assertTrue(display.matches(copy));
            for (EditText field : inputs) {
                assertTrue(field.isShown());
                assertEquals(0, field.length());
            }
        }

        void assertErased() {
            assertFalse(display.isShown());
            for (char digit : displayed) assertTrue(digit == 0);
            if (!dialog.isShowing()) assertFalse(display.matches(copy));
        }

        void submit() {
            assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
            shadowOf(Looper.getMainLooper()).idle();
        }

        void confirm() {
            inputs.get(inputs.size() - 1).setText(copy, 0, copy.length);
            submit();
        }

        void submitMismatch() {
            String wrong = copy[0] == NEW.charAt(0) ? NEXT : NEW;
            assertTrue(PinStore.isStrong(wrong.toCharArray()));
            inputs.get(inputs.size() - 1).setText(wrong);
            submit();
        }

        void confirmInArabic() {
            char[] local = copy.clone();
            try {
                for (int i = 0; i < local.length; i++) {
                    local[i] = local[i] <= '9' ? (char) ('٠' + local[i] - '0') : Character.toLowerCase(local[i]);
                }
                EditText field = inputs.get(inputs.size() - 1);
                field.setText(local, 0, local.length);
                for (int i = 0; i < copy.length; i++) assertTrue(copy[i] == field.getText().charAt(i));
                submit();
            } finally {
                Arrays.fill(local, '\0');
            }
        }

        void verifySaved(PinStore pins, SharedPreferences prefs) throws Exception {
            assertErased();
            for (Object value : prefs.getAll().values()) {
                if (value instanceof String text) assertNoPlaintext(text);
            }
            pins.verify(copy);
        }

        @Override public void close() {
            Arrays.fill(copy, '\0');
        }
    }

    private static void submitCurrent(AlertDialog gate, String current) throws InterruptedException {
        assertTrue(views(gate, PaperCodeView.class).isEmpty());
        assertTrue(views(gate, CheckBox.class).isEmpty());
        List<EditText> fields = views(gate, EditText.class);
        assertEquals(1, fields.size());
        EditText input = fields.get(0);
        assertTrue(input.isShown());
        assertTrue(input.getTransformationMethod() instanceof PasswordTransformationMethod);
        input.setText(current);
        assertArrayEquals(PinStore.normalize(current), input.getText().toString().toCharArray());
        assertTrue(gate.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (gate.isShowing() && !gate.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled()
                && System.nanoTime() < deadline) {
            Thread.sleep(25);
            shadowOf(Looper.getMainLooper()).idle();
        }
        assertEquals(0, input.length());
    }

    private static AlertDialog authorizeChange(AlertDialog gate, String current) throws InterruptedException {
        submitCurrent(gate, current);
        assertFalse(gate.isShowing());
        AlertDialog result = ShadowAlertDialog.getLatestAlertDialog();
        assertNotSame(gate, result);
        assertTrue(result.isShowing());
        assertNotEquals(0, result.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE);
        return result;
    }

    private static AlertDialog prompt(Activity activity, PinDialog.Mode mode, AtomicInteger successes) {
        PinDialog.show(activity, mode, successes::incrementAndGet);
        shadowOf(Looper.getMainLooper()).idle();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog.isShowing());
        assertNotEquals(0, dialog.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE);
        assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).getFilterTouchesWhenObscured());
        return dialog;
    }

    private static void awaitSuccess(AtomicInteger successes) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (successes.get() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(25);
            shadowOf(Looper.getMainLooper()).idle();
        }
        assertEquals(1, successes.get());
    }

    private static <T extends View> List<T> views(AlertDialog dialog, Class<T> type) {
        List<T> found = new ArrayList<>();
        collect(dialog.getWindow().getDecorView(), type, found);
        return found;
    }

    private static <T extends View> void collect(View view, Class<T> type, List<T> out) {
        if (type.isInstance(view)) out.add(type.cast(view));
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), type, out);
        }
    }
}
