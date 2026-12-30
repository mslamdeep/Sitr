package app.sitr.local;

import android.app.admin.DevicePolicyManager;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.UnknownHostException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;

/** A fresh-device provisioning record for one complete, byte-identical APK. */
final class QrPayload {
    static final long MAX_APK = 64L * 1024L * 1024L;
    private static final String ADMIN = "app.sitr.local/app.sitr.local.AdminReceiver";
    private static final String RELEASES = "https://github.com/mslamdeep/Sitr/releases/download/";
    private static final String ASSETS = "release-assets.githubusercontent.com";
    // GitHub's numeric ID for mslamdeep/Sitr. A renamed or transferred route must fail closed.
    private static final String ASSET_PATH = "/github-production-release-asset/1515076100/"
            + "[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}";

    private QrPayload() {}

    /** A local diagnostic, never the server's response body, request URI or exception message. */
    static final class HostingError extends IOException {
        HostingError(String message) { super(message); }
    }

    // Candidate only. The UI verifies the hosted bytes against the installed APK
    // before it can generate a QR. Never suggest a debug, lab or arbitrary future build.
    static String publishedApk(String version, boolean debuggable) {
        if (debuggable || version == null || !version.matches("[0-9]+\\.[0-9]+\\.[0-9]+")
                || !(version.equals(BuildConfig.VERSION_NAME) || version.matches("0\\.8\\.[0-3]"))) return "";
        return RELEASES + "v" + version + "/Sitr-" + version + "-release.apk";
    }

    static boolean officialRelease(URI uri) {
        String link = uri.toASCIIString();
        if (!link.startsWith(RELEASES)) return false;
        String asset = link.substring(RELEASES.length());
        return asset.equals("windows-v1.16.0/Sitr-0.8.0-release.apk")
                || asset.matches("v([0-9]+\\.[0-9]+\\.[0-9]+)/Sitr-\\1-release\\.apk");
    }

    // The URL is visible to anyone holding the QR. Keep it simple and public:
    // no user info, query tokens, fragments, encoded separators or numeric hosts.
    static URI publicApk(String value) {
        if (value == null || value.length() > 480 || !value.startsWith("https://")) {
            throw new IllegalArgumentException();
        }
        URI uri = URI.create(value);
        String host = uri.getHost();
        String path = uri.getRawPath();
        if (host == null || !host.equals(uri.getRawAuthority()) || host.length() > 253
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || !host.matches("(?i)[a-z0-9.-]+\\.[a-z]{2,63}")
                || host.matches("(?i).+\\.(?:localhost|local|lan|internal|onion|arpa|invalid|test)")
                || path == null || !path.toLowerCase(Locale.ROOT).endsWith(".apk")
                || !path.matches("/[a-zA-Z0-9._~/-]+") || path.contains("//")) {
            throw new IllegalArgumentException();
        }
        for (String part : path.substring(1).split("/")) {
            if (part.isEmpty() || part.charAt(0) == '.') throw new IllegalArgumentException();
        }
        // A signed CDN link is temporary and must never be supplied by the user or encoded.
        if (ASSETS.equalsIgnoreCase(host)
                || (host.matches("(?i)(?:.+\\.)?github\\.com") && !officialRelease(uri))) {
            throw new IllegalArgumentException();
        }
        return uri;
    }

    private static HostingError redirectError() {
        return new HostingError(I18n.t("الرابط يعيد التوجيه. أدخل عنوان ملف APK النهائي مباشرةً."));
    }

    // The signed query is used for this one request only, never for the QR or diagnostics.
    private static URI releaseAsset(String value) throws HostingError {
        if (value == null || value.length() > 8192) throw redirectError();
        try {
            URI asset = URI.create(value);
            if ("https".equals(asset.getScheme()) && ASSETS.equals(asset.getRawAuthority())
                    && asset.getRawFragment() == null && asset.getRawPath().matches(ASSET_PATH)
                    && value.equals(asset.toASCIIString())) return asset;
        } catch (IllegalArgumentException ignored) {
            // The parser's exception can include the entire signed URL.
        }
        throw redirectError();
    }

    interface Connections {
        HttpsURLConnection open(URI url) throws IOException;
    }

    // The consent dialog names both hosts only for a versioned official Sitr release.
    // Every other source still requires a single direct response. Never copy headers.
    static byte[] downloadDigest(URI location, boolean githubConsent, long length, long deadline,
                                 Connections connections)
            throws IOException, NoSuchAlgorithmException {
        URI request = publicApk(location.toASCIIString());
        if (length <= 0 || length > MAX_APK || githubConsent != officialRelease(request)) {
            throw new IOException();
        }
        boolean redirected = false;
        boolean retriedDns = false;
        while (true) {
            if (Thread.currentThread().isInterrupted() || System.nanoTime() - deadline >= 0) {
                throw new IOException();
            }
            HttpsURLConnection remote = connections.open(request);
            try {
                int status;
                try {
                    status = response(remote, request, deadline);
                } catch (UnknownHostException unavailable) {
                    // A cold Android process can briefly lack a usable default route. Retry
                    // only name resolution on this same hop, never a rejected HTTP response.
                    if (retriedDns || deadline - System.nanoTime() <= 750_000_000L) throw unavailable;
                    retriedDns = true;
                    try {
                        Thread.sleep(750);
                    } catch (InterruptedException cancelled) {
                        Thread.currentThread().interrupt();
                        throw new IOException();
                    }
                    continue;
                }
                if (status == 302 && githubConsent && !redirected) {
                    request = releaseAsset(remote.getHeaderField("Location"));
                    redirected = true;
                    continue;
                }
                if (status / 100 == 3) throw redirectError();
                return readPackage(remote, status, length, deadline);
            } finally {
                remote.disconnect();
            }
        }
    }

    private static int response(HttpsURLConnection remote, URI request, long deadline)
            throws IOException {
        String expected = request.toASCIIString();
        if (!expected.equals(remote.getURL().toExternalForm())
                || Thread.currentThread().isInterrupted() || System.nanoTime() - deadline >= 0) {
            throw new IOException();
        }
        remote.setInstanceFollowRedirects(false);
        remote.setUseCaches(false);
        remote.setAllowUserInteraction(false);
        remote.setConnectTimeout(7000);
        remote.setReadTimeout(7000);
        remote.setRequestProperty("Accept-Encoding", "identity");
        remote.setRequestProperty("Cache-Control", "no-store");
        int status = remote.getResponseCode();
        if (!expected.equals(remote.getURL().toExternalForm())) throw redirectError();
        return status;
    }

    private static byte[] readPackage(HttpsURLConnection remote, int status, long length, long deadline)
            throws IOException, NoSuchAlgorithmException {
        if (status == 401 || status == 403) {
            throw new HostingError(I18n.t("يتطلب الخادم إذنًا للتنزيل. يحتاج معالج أندرويد رابطًا عامًا دون تسجيل دخول."));
        }
        if (status == 404) throw new HostingError(I18n.t("لم يجد الخادم الملف. راجع اسم الملف ومساره."));
        if (status != 200) throw new HostingError(I18n.t("لم يُرجع الخادم ملفًا كاملًا. راجع إعداد الاستضافة."));
        String content = remote.getContentType();
        if (content != null && content.toLowerCase(Locale.ROOT).startsWith("text/html")) {
            throw new HostingError(I18n.t("يشير الرابط إلى صفحة ويب. استخدم رابط تنزيل ملف APK نفسه."));
        }
        long announced = remote.getContentLengthLong();
        if (announced >= 0 && announced != length) {
            throw new HostingError(I18n.t("حجم الملف مختلف. استخدم ملف APK نفسه الذي ثبّتّ منه سِتر هنا."));
        }
        String encoding = remote.getContentEncoding();
        if (encoding != null && !encoding.equalsIgnoreCase("identity")) {
            throw new HostingError(I18n.t("يُعيد الخادم ضغط الملف. اضبطه لإرسال ملف APK الأصلي مباشرةً."));
        }
        try (InputStream input = remote.getInputStream()) {
            return digest(input, length, deadline);
        }
    }

    static byte[] digest(InputStream stream, long exactLength, long deadlineNanos)
            throws IOException, NoSuchAlgorithmException {
        if (exactLength < 1 || exactLength > MAX_APK) throw new IOException();
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[16 * 1024];
        long seen = 0;
        while (true) {
            if (Thread.currentThread().isInterrupted() || System.nanoTime() - deadlineNanos >= 0) {
                throw new IOException();
            }
            int n = stream.read(buffer, 0, (int)Math.min(buffer.length, exactLength - seen + 1));
            if (n == -1) break;
            if (n == 0 || seen + n > exactLength) throw new IOException();
            sha.update(buffer, 0, n);
            seen += n;
        }
        if (seen != exactLength) throw new IOException();
        return sha.digest();
    }

    static BitMatrix verified(URI location, byte[] installed, byte[] download)
            throws JSONException, WriterException {
        String url = publicApk(location.toASCIIString()).toASCIIString();
        if (installed == null || installed.length != 32 || download == null
                || !MessageDigest.isEqual(installed, download)) {
            throw new IllegalArgumentException();
        }
        String checksum = Base64.getUrlEncoder().withoutPadding().encodeToString(installed);
        JSONObject record = new JSONObject();
        record.put(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME, ADMIN);
        record.put(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION, url);
        record.put(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_PACKAGE_CHECKSUM, checksum);
        // Android 14–16 reads this from the initial request for full management.
        // The GET_PROVISIONING_MODE result is only consulted for this flag on work profiles.
        record.put(DevicePolicyManager.EXTRA_PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED, true);
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.MARGIN, 4);
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        return new QRCodeWriter().encode(record.toString(), BarcodeFormat.QR_CODE, 0, 0, hints);
    }
}
