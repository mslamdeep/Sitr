package app.sitr.local;

import android.app.AlertDialog;
import android.app.admin.DevicePolicyManager;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowAlertDialog;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.UnknownHostException;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;

import static org.junit.Assert.*;

/** The connection is simulated. No live download or enrollment is started. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34, 35, 36}, shadows = {QrSetupTest.LocalSigner.class},
        instrumentedPackages = {"app.sitr.local.EnrollmentIdentity"})
public class QrSetupTest {
    private static final String SOURCE = "https://downloads.example.org/app/Sitr-1.2.apk";
    private static final String OLD_RELEASE =
            "https://github.com/mslamdeep/Sitr/releases/download/v0.9.1/Sitr-0.9.1-release.apk";

    @Implements(className = "app.sitr.local.EnrollmentIdentity", isInAndroidSdk = false)
    public static class LocalSigner {
        static boolean trusted;
        @Implementation protected static boolean trustedSelf(Context context) { return trusted; }
    }

    @Before public void reset() { LocalSigner.trusted = true; }

    /** HTTP responses are simulated entirely in memory, including failures. */
    private static final class Host extends HttpsURLConnection {
        byte[] body = {1, 2, 3};
        int status = 200;
        int reads;
        String type = "application/vnd.android.package-archive";
        String encoding;
        long advertised = 3;
        String location;
        boolean closed;

        Host() throws IOException { super(URI.create(SOURCE).toURL()); }
        @Override public void connect() { throw new AssertionError("No network"); }
        @Override public void disconnect() { closed = true; }
        @Override public boolean usingProxy() { return false; }
        @Override public String getCipherSuite() { return ""; }
        @Override public Certificate[] getLocalCertificates() { return null; }
        @Override public Certificate[] getServerCertificates() { return null; }
        @Override public int getResponseCode() throws IOException {
            if (status == -1) throw new UnknownHostException();
            assertFalse(getInstanceFollowRedirects());
            assertFalse(getUseCaches());
            assertFalse(getAllowUserInteraction());
            assertTrue(getConnectTimeout() > 0 && getReadTimeout() > 0);
            return status;
        }
        @Override public String getContentType() { return type; }
        @Override public String getContentEncoding() { return encoding; }
        @Override public long getContentLengthLong() { return advertised; }
        @Override public String getHeaderField(String name) {
            return "Location".equalsIgnoreCase(name) ? location : null;
        }
        @Override public InputStream getInputStream() throws IOException {
            reads++;
            return new ByteArrayInputStream(body);
        }
    }

    private static byte[] digestFrom(Host server) throws Exception {
        return QrPayload.downloadDigest(URI.create(SOURCE), 3,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(5), request -> server);
    }

    @Test @Config(sdk = 36)
    public void transientDnsRetriesOnceOnSameHost() throws Exception {
        Host failed = new Host();
        failed.status = -1;
        Host recovered = new Host();
        int[] calls = {0};
        byte[] result = QrPayload.downloadDigest(URI.create(SOURCE), 3,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(8), request -> {
                    assertEquals(URI.create(SOURCE), request);
                    return calls[0]++ == 0 ? failed : recovered;
                });
        assertEquals(2, calls[0]);
        assertTrue(failed.closed && recovered.closed);
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(recovered.body), result);

        calls[0] = 0;
        assertThrows(UnknownHostException.class, () -> QrPayload.downloadDigest(
                URI.create(SOURCE), 3, System.nanoTime() + TimeUnit.SECONDS.toNanos(8),
                request -> {
                    assertEquals(URI.create(SOURCE), request);
                    calls[0]++;
                    Host offline = new Host();
                    offline.status = -1;
                    return offline;
                }));
        assertEquals(2, calls[0]);
    }

    @Test public void oldReleaseLinksAreRejectedBeforeAnyRequest() {
        for (String link : new String[]{OLD_RELEASE, OLD_RELEASE.replace("v0.9.1", "windows-v1.16.0"),
                "https://release-assets.githubusercontent.com/file.apk", "https://www.github.com/file.apk"}) {
            assertThrows(IllegalArgumentException.class, () -> QrPayload.publicApk(link));
            assertThrows(IllegalArgumentException.class, () -> QrPayload.downloadDigest(URI.create(link), 3,
                    System.nanoTime() + TimeUnit.SECONDS.toNanos(5), uri -> {
                        throw new AssertionError("Unexpected request");
                    }));
        }
    }

    @Test public void directLinkCannotRedirectEvenToAnotherValidApk() throws Exception {
        Host first = new Host();
        first.status = 302;
        first.location = "https://downloads.example.org/other.apk";
        int[] calls = {0};
        assertThrows(QrPayload.HostingError.class, () -> QrPayload.downloadDigest(URI.create(SOURCE), 3,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(5), uri -> {
                    assertEquals(URI.create(SOURCE), uri);
                    calls[0]++;
                    return first;
                }));
        assertTrue(first.closed);
        assertEquals(0, first.reads);
        assertEquals(1, calls[0]);
    }

    @Test public void directHostChecksumRoundTripsThroughTheQrReader() throws Exception {
        Host server = new Host();
        byte[] expected = MessageDigest.getInstance("SHA-256").digest(server.body);
        byte[] actual = digestFrom(server);
        assertTrue(server.closed);
        assertEquals(1, server.reads);
        assertDecoded(QrPayload.verified(URI.create(SOURCE), expected, actual), SOURCE, expected);
    }

    @Test public void redirectsPrivatePagesAndWrongLengthsAreRejectedBeforeReading() throws Exception {
        Host server = new Host();
        for (int status : new int[]{204, 206, 301, 302, 307, 308, 401, 403, 404, 500}) {
            server.status = status;
            assertThrows(QrPayload.HostingError.class, () -> digestFrom(server));
        }
        server.status = 200;
        server.type = "text/html; charset=UTF-8";
        assertThrows(QrPayload.HostingError.class, () -> digestFrom(server));
        server.type = "application/octet-stream";
        server.encoding = "gzip";
        assertThrows(QrPayload.HostingError.class, () -> digestFrom(server));
        server.encoding = null;
        server.advertised = 5;
        assertThrows(QrPayload.HostingError.class, () -> digestFrom(server));
        assertEquals(0, server.reads);
    }

    @Test public void lengthAloneNeverAuthorizesTheRemoteApk() throws Exception {
        Host server = new Host();
        byte[] local = fingerprint(server.body.clone(), 3);
        assertArrayEquals(local, digestFrom(server));
        server.body[1] = 6;
        byte[] different = digestFrom(server);
        assertThrows(IllegalArgumentException.class,
                () -> QrPayload.verified(URI.create(SOURCE), local, different));
        server.advertised = -1;
        server.body = new byte[]{1, 2, 3, 4};
        assertThrows(IOException.class, () -> digestFrom(server));
    }

    private static byte[] fingerprint(byte[] content, long length) throws Exception {
        return QrPayload.digest(new ByteArrayInputStream(content), length,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(5));
    }

    @Test public void decodableCodeRequestsSystemAppRetentionAndOnlyTheRequiredFields() throws Exception {
        byte[] content = new byte[37109];
        for (int i = 0; i < content.length; i++) content[i] = (byte)(i * 19);
        byte[] local = MessageDigest.getInstance("SHA-256").digest(content);
        byte[] remote = fingerprint(content, content.length);
        assertArrayEquals(local, remote);
        assertDecoded(QrPayload.verified(QrPayload.publicApk(SOURCE), local, remote), SOURCE, local);
    }

    private static void assertDecoded(BitMatrix qr, String source, byte[] local) throws Exception {
        int size = qr.getWidth() * 5;
        int[] pixels = new int[size * size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                pixels[y * size + x] = qr.get(x / 5, y / 5) ? 0xff000000 : 0xffffffff;
            }
        }
        Result decoded = new QRCodeReader().decode(new BinaryBitmap(
                new HybridBinarizer(new RGBLuminanceSource(size, size, pixels))));
        assertEquals(BarcodeFormat.QR_CODE, decoded.getBarcodeFormat());
        JSONObject record = new JSONObject(decoded.getText());
        assertEquals(4, record.length());
        assertEquals(Boolean.TRUE,
                record.get(DevicePolicyManager.EXTRA_PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED));
        assertEquals("app.sitr.local/app.sitr.local.AdminReceiver",
                record.getString(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME));
        assertEquals(source,
                record.getString(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION));
        String checksum = record.getString(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_PACKAGE_CHECKSUM);
        assertTrue(checksum.matches("[a-zA-Z0-9_-]{43}"));
        assertArrayEquals(local, Base64.getUrlDecoder().decode(checksum));
    }

    @Test public void onlyPublicDirectHttpsAccepted() {
        assertEquals(URI.create(SOURCE), QrPayload.publicApk(SOURCE));
        for (String invalid : new String[]{
                "", "file:///tmp/app.apk", "http://example.org/app.apk", "https://example.org/app",
                "https://127.0.0.1/a.apk", "https://[::1]/a.apk", "https://localhost/a.apk",
                "https://printer.local/a.apk", "https://server.internal/a.apk",
                "https://user:abc@example.org/app.apk", "https://example.org:8080/app.apk",
                SOURCE + "?token=redacted", SOURCE + "#fragment", "https://example.org/a/../b.apk",
                "https://example.org/a/%2Ftoken.apk", "https://example.org//a.apk",
                "https://example.org/app.apk\r\nCookie: private", "https://example.org/a.apk.exe",
                "https://example.org/" + new String(new char[480]).replace('\0', 'a') + ".apk"}) {
            assertThrows(IllegalArgumentException.class, () -> QrPayload.publicApk(invalid));
        }
    }

    @Test public void alteredShortOversizedAndTimedOutContentCannotProduceCode() throws Exception {
        byte[] first = fingerprint(new byte[]{1, 2, 3}, 3);
        byte[] altered = fingerprint(new byte[]{1, 2, 4}, 3);
        assertThrows(IllegalArgumentException.class,
                () -> QrPayload.verified(URI.create(SOURCE), first, altered));
        assertThrows(IllegalArgumentException.class,
                () -> QrPayload.verified(URI.create(SOURCE), new byte[0], new byte[0]));
        assertThrows(IOException.class, () -> fingerprint(new byte[2], 3));
        assertThrows(IOException.class, () -> fingerprint(new byte[4], 3));
        assertThrows(IOException.class, () -> fingerprint(new byte[0], 0));
        assertThrows(IOException.class, () -> fingerprint(new byte[3], QrPayload.MAX_APK + 1));
        assertThrows(IOException.class, () -> QrPayload.digest(
                new ByteArrayInputStream(new byte[3]), 3, System.nanoTime() - 1));
    }

    private static <T extends View> T first(View view, Class<T> type) {
        if (type.isInstance(view)) return type.cast(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            for (int i = 0; i < group.getChildCount(); i++) {
                T hit = first(group.getChildAt(i), type);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private static boolean contains(View view, String text) {
        if (view instanceof TextView && ((TextView)view).getText().toString().contains(text)) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (contains(group.getChildAt(i), text)) return true;
            }
        }
        return false;
    }

    @Test public void trustedInstallStartsEmptyAndDoesNotSuggestARelease() {
        try (ActivityController<QrSetupActivity> owner = Robolectric.buildActivity(QrSetupActivity.class).setup()) {
            View root = owner.get().findViewById(android.R.id.content);
            EditText field = first(root, EditText.class);
            assertEquals("", field.getText().toString());
            assertFalse(contains(root, "GitHub"));
            assertFalse(contains(root, "github.com"));
            field.setText(OLD_RELEASE);
            assertTrue(first(root, Button.class).performClick());
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog == null || !dialog.isShowing());
            assertTrue(field.isEnabled());
            assertEquals(View.GONE, first(root, QrSetupActivity.CodeView.class).getVisibility());
        }
    }

    @Test public void validUrlStillNeedsExplicitConfirmationAndCancelLeavesFormIdle() {
        try (ActivityController<QrSetupActivity> owner = Robolectric.buildActivity(QrSetupActivity.class).setup()) {
            View root = owner.get().findViewById(android.R.id.content);
            EditText field = first(root, EditText.class);
            Button check = first(root, Button.class);
            assertNotNull(field);
            assertNotNull(check);
            assertFalse(field.isSaveEnabled());
            field.setText(SOURCE);
            assertTrue(check.performClick());
            AlertDialog consent = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(consent);
            assertTrue(consent.isShowing());
            View disclosure = consent.getWindow().getDecorView();
            assertTrue(contains(disclosure, URI.create(SOURCE).getHost()));
            assertFalse(contains(disclosure, "github.com"));
            assertTrue(consent.getButton(AlertDialog.BUTTON_POSITIVE).getFilterTouchesWhenObscured());
            assertTrue(field.isEnabled());
            assertTrue(check.isEnabled());
            consent.cancel();
            assertTrue(field.isEnabled());
            assertTrue(check.isEnabled());
        }
    }

    @Test public void untrustedInstallationCannotRequestDownloads() {
        LocalSigner.trusted = false;
        try (ActivityController<QrSetupActivity> owner = Robolectric.buildActivity(QrSetupActivity.class).setup()) {
            View root = owner.get().findViewById(android.R.id.content);
            assertFalse(first(root, EditText.class).isEnabled());
            assertFalse(first(root, Button.class).isEnabled());
        }
    }

    @Test public void recreationRequiresNewAddressAndConsent() {
        try (ActivityController<QrSetupActivity> owner = Robolectric.buildActivity(QrSetupActivity.class).setup()) {
            View root = owner.get().findViewById(android.R.id.content);
            first(root, EditText.class).setText(SOURCE);
            assertTrue(first(root, Button.class).performClick());
            AlertDialog consent = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(consent.isShowing());
            owner.recreate();
            View restored = owner.get().findViewById(android.R.id.content);
            assertFalse(consent.isShowing());
            assertEquals("", first(restored, EditText.class).getText().toString());
            assertEquals(View.GONE, first(restored, QrSetupActivity.CodeView.class).getVisibility());
            int secure = WindowManager.LayoutParams.FLAG_SECURE;
            assertEquals(secure, owner.get().getWindow().getAttributes().flags & secure);
        }
    }

    @Test public void codeFitsShortViewportAndExpandsAgainWhenHeightReturns() throws Exception {
        try (ActivityController<QrSetupActivity> owner = Robolectric.buildActivity(QrSetupActivity.class).setup()) {
            QrSetupActivity.CodeView code = new QrSetupActivity.CodeView(owner.get());
            byte[] digest = fingerprint(new byte[]{1, 2, 3}, 3);
            BitMatrix matrix = QrPayload.verified(URI.create(SOURCE), digest, digest);
            code.show(matrix);
            int width = View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY);
            int height = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
            code.fitHeight(401);
            code.measure(width, height);
            assertEquals(720, code.getMeasuredWidth());
            assertEquals(401, code.getMeasuredHeight());
            assertTrue(code.getMeasuredHeight() >= matrix.getHeight());
            code.fitHeight(1280);
            code.measure(width, height);
            assertEquals(720, code.getMeasuredHeight());
            code.show(null);
            assertEquals(View.GONE, code.getVisibility());
        }
    }
}
