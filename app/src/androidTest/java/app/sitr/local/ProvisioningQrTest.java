package app.sitr.local;

import android.app.admin.DevicePolicyManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Bundle;
import android.provider.Settings;
import android.test.InstrumentationTestCase;
import android.test.InstrumentationTestRunner;
import android.view.View;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.HttpsURLConnection;

/** Read-only checks. No enrollment intent, state changes, file installation or owner simulation. */
@SuppressWarnings("deprecation")
public final class ProvisioningQrTest extends InstrumentationTestCase {
    private static final URI RELEASE = URI.create(
            "https://github.com/mslamdeep/Sitr/releases/download/v0.9.1/Sitr-0.9.1-release.apk");
    private static final long APK_SIZE = 28_407_675L;
    // Independent SHA-256 fixture for the public APK, not the installed debug build.
    private static final String CHECKSUM = "6cVPMH_tWafiIKm0CZEMqIhTVjFfcJ1krJjbWr_jo9Q";

    private static byte[] publishedDigest() {
        return Base64.getUrlDecoder().decode(CHECKSUM);
    }

    public void testRenderedQr() throws Throwable {
        assertRenderedQr(publishedDigest());
    }

    public void testMismatchedHashRejected() throws Exception {
        byte[] changed = publishedDigest();
        changed[0] ^= 1;
        try {
            QrPayload.verified(RELEASE, publishedDigest(), changed);
            fail("A mismatched APK produced a QR code");
        } catch (IllegalArgumentException expected) {
            // A one-bit mismatch must stop generation before anything is rendered.
        }
    }

    public void testProvisioningStatus() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        DevicePolicyManager dpm = context.getSystemService(DevicePolicyManager.class);
        assertNotNull(dpm);
        Bundle status = new Bundle();
        status.putBoolean("device_provisioned", Settings.Global.getInt(
                context.getContentResolver(), Settings.Global.DEVICE_PROVISIONED) != 0);
        status.putBoolean("provisioning_allowed", dpm.isProvisioningAllowed(
                DevicePolicyManager.ACTION_PROVISION_MANAGED_DEVICE));
        status.putBoolean("trusted_signer_and_admin", EnrollmentIdentity.trustedSelf(context));
        status.putBoolean("sitr_device_owner", dpm.isDeviceOwnerApp(context.getPackageName()));
        getInstrumentation().sendStatus(2, status);
    }

    /** Only exact -e class app.sitr.local.ProvisioningQrTest#testLivePublishedApk opts in. */
    public void testLivePublishedApk() throws Throwable {
        Bundle args = getInstrumentation() instanceof InstrumentationTestRunner
                ? ((InstrumentationTestRunner)getInstrumentation()).getArguments() : null;
        String selection = getClass().getName() + "#testLivePublishedApk";
        boolean enabled = args != null && selection.equals(args.getString("class"));
        Bundle status = new Bundle();
        status.putBoolean("live_apk_requested", enabled);
        getInstrumentation().sendStatus(2, status);
        if (!enabled) return;

        byte[] digest;
        int[] requests = {0};
        try {
            digest = QrPayload.downloadDigest(RELEASE, true, APK_SIZE,
                    System.nanoTime() + TimeUnit.SECONDS.toNanos(25),
                    request -> {
                        requests[0]++;
                        return (HttpsURLConnection)request.toURL().openConnection();
                    });
        } catch (Exception failure) {
            // Network exception messages and causes may contain the temporary signed address.
            StringBuilder summary = new StringBuilder("Release request ").append(requests[0]);
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                summary.append(" ").append(cause.getClass().getSimpleName());
                if (cause instanceof android.system.ErrnoException) {
                    summary.append(" errno ").append(((android.system.ErrnoException) cause).errno);
                }
                StackTraceElement[] trace = cause.getStackTrace();
                if (trace.length != 0) summary.append(" at ").append(trace[0].getClassName())
                        .append(".").append(trace[0].getMethodName());
            }
            fail(summary.toString());
            return;
        }
        assertTrue("Published APK checksum mismatch", MessageDigest.isEqual(publishedDigest(), digest));
        assertRenderedQr(digest);
    }

    private void assertRenderedQr(byte[] digest) throws Throwable {
        BitMatrix matrix = QrPayload.verified(RELEASE, publishedDigest(), digest);
        final int width = 840, height = 680;
        int[] pixels = new int[width * height];
        runTestOnUiThread(() -> {
            QrSetupActivity.CodeView view = new QrSetupActivity.CodeView(
                    getInstrumentation().getTargetContext());
            view.show(matrix);
            view.fitHeight(height);
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            assertEquals(height, view.getMeasuredHeight());
            view.layout(0, 0, width, height);
            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            try {
                view.draw(new Canvas(bitmap));
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
            } finally {
                bitmap.recycle();
            }
        });
        Result result = new QRCodeReader().decode(new BinaryBitmap(
                new HybridBinarizer(new RGBLuminanceSource(width, height, pixels))));
        assertEquals(BarcodeFormat.QR_CODE, result.getBarcodeFormat());
        try {
            JSONObject payload = new JSONObject(result.getText());
            assertEquals(4, payload.length());
            assertTrue("Unexpected administrator", "app.sitr.local/app.sitr.local.AdminReceiver".equals(
                    payload.opt(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME)));
            assertTrue("Expected the stable release address", RELEASE.toASCIIString().equals(
                    payload.opt(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION)));
            assertTrue("Unexpected package checksum", CHECKSUM.equals(
                    payload.opt(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_PACKAGE_CHECKSUM)));
            assertTrue("Expected system app retention", Boolean.TRUE.equals(
                    payload.opt(DevicePolicyManager.EXTRA_PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED)));
        } catch (JSONException malformed) {
            fail("QR did not contain a provisioning record");
        }
    }
}
