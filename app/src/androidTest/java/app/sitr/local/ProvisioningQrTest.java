package app.sitr.local;

import android.app.admin.DevicePolicyManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Bundle;
import android.provider.Settings;
import android.test.InstrumentationTestCase;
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

import java.io.File;
import java.io.FileInputStream;
import java.net.URI;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

/** Read-only checks. No enrollment intent, state changes, file installation or owner simulation. */
@SuppressWarnings("deprecation")
public final class ProvisioningQrTest extends InstrumentationTestCase {
    // A placeholder host for decoding assertions only. These tests make no network requests.
    private static final URI SOURCE = URI.create("https://downloads.example.org/sitr.apk");

    private byte[] installedDigest() throws Exception {
        Context target = getInstrumentation().getTargetContext();
        File apk = new File(target.getApplicationInfo().sourceDir);
        try (FileInputStream input = new FileInputStream(apk)) {
            return QrPayload.digest(input, apk.length(), System.nanoTime() + TimeUnit.SECONDS.toNanos(25));
        }
    }

    public void testRenderedQr() throws Throwable {
        assertRenderedQr(installedDigest());
    }

    public void testMismatchedHashRejected() throws Exception {
        byte[] actual = installedDigest();
        byte[] changed = actual.clone();
        changed[0] ^= 1;
        try {
            QrPayload.verified(SOURCE, actual, changed);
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

    private void assertRenderedQr(byte[] digest) throws Throwable {
        BitMatrix matrix = QrPayload.verified(SOURCE, digest, digest);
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
            assertTrue("Expected the supplied direct address", SOURCE.toASCIIString().equals(
                    payload.opt(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION)));
            String expectedChecksum = Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
            assertTrue("Unexpected package checksum", expectedChecksum.equals(
                    payload.opt(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_PACKAGE_CHECKSUM)));
            assertTrue("Expected system app retention", Boolean.TRUE.equals(
                    payload.opt(DevicePolicyManager.EXTRA_PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED)));
        } catch (JSONException malformed) {
            fail("QR did not contain a provisioning record");
        }
    }
}
