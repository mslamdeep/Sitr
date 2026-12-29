package app.sitr.local;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.text.Html;
import android.util.JsonReader;
import android.util.JsonToken;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

/** Called by the explicit image-search action on a worker. Never open source pages or originals. */
final class ImageResults {
    private ImageResults() {}

    private static final String SEARCH = "https://www.bing.com/images/search?adlt=strict&q=";
    private static final Pattern THUMB = Pattern.compile(
            "https://ts[1-4]\\.mm\\.bing\\.net/th\\?id=OIP\\.[A-Za-z0-9_-]{12,100}&pid=15\\.1");
    private static final int MAX_HTML = 1024 * 1024;
    private static final int MAX_JPEG = 256 * 1024;
    private static final int SIDE = 480;

    static List<String> search(String query, ImageHosts hosts) throws IOException {
        String destination = endpoint(query);
        String source = SuggestiveHosts.address(query.trim());
        if (source != null && new PhotoCheck(hosts).source(source, true)) throw new IOException();
        byte[] page = get(destination, "text/html", MAX_HTML);
        return parse(new String(page, StandardCharsets.UTF_8), hosts);
    }

    static String endpoint(String input) throws IOException {
        if (input == null || input.length() > 400) throw new IOException();
        String query = input.trim();
        if (query.isEmpty() || SearchTerms.blocked(query)) throw new IOException();
        return SEARCH + URLEncoder.encode(query, "UTF-8");
    }

    static byte[] thumbnail(String url) throws IOException {
        if (!allowed(url)) throw new IOException();
        return jpeg(get(url, "image/jpeg", MAX_JPEG));
    }

    static boolean allowed(String url) {
        return url != null && THUMB.matcher(url).matches();
    }

    private static byte[] get(String url, String type, int limit) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException();
        HttpsURLConnection connection = (HttpsURLConnection) new URL(url).openConnection();
        try {
            long start = System.nanoTime();
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(6000);
            connection.setReadTimeout(5000);
            connection.setRequestProperty("User-Agent", "Sitr/0.7.5 (Android; image search)");
            connection.setRequestProperty("Accept", type);
            connection.setRequestProperty("Accept-Encoding", "identity");
            if (connection.getResponseCode() != 200) throw new IOException();
            String encoding = connection.getContentEncoding();
            String mime = connection.getContentType();
            long size = connection.getContentLengthLong();
            if ((encoding != null && !"identity".equalsIgnoreCase(encoding))
                    || mime == null || !type.equalsIgnoreCase(mime.split(";", 2)[0].trim())
                    || size > limit) throw new IOException();
            try (InputStream stream = connection.getInputStream()) {
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                while (true) {
                    if (Thread.currentThread().isInterrupted()
                            || System.nanoTime() - start > 12_000_000_000L) throw new IOException();
                    int n = stream.read(buffer);
                    if (n == -1) break;
                    if (data.size() + n > limit) throw new IOException();
                    data.write(buffer, 0, n);
                }
                if (data.size() == 0 || (size >= 0 && size != data.size())) throw new IOException();
                return data.toByteArray();
            }
        } catch (IOException failure) {
            // Transport exceptions may contain the full URL, including the search text.
            throw new IOException();
        } finally {
            connection.disconnect();
        }
    }

    static List<String> parse(String html) {
        return parse(html, ImageHosts.EMPTY);
    }

    static List<String> parse(String html, ImageHosts hosts) {
        Set<String> urls = new LinkedHashSet<>();
        int offset = 0, candidates = 0;
        while (urls.size() < 24 && candidates < 96 && !Thread.currentThread().isInterrupted()) {
            int start = html.indexOf("<a ", offset);
            if (start < 0) break;
            int end = html.indexOf('>', start + 3);
            if (end < 0) break;
            offset = end + 1;
            if (end - start > 16384) continue;
            String tag = html.substring(start, end);
            if (!tag.contains(" class=\"iusc\"")) continue;
            int m = tag.indexOf(" m=\"");
            if (m < 0) continue;
            int close = tag.indexOf('"', m + 4);
            if (close < 0) continue;
            candidates++;
            try {
                PhotoCheck check = new PhotoCheck(hosts);
                if (blockedAttribute(tag, "aria-label", check) || blockedAttribute(tag, "title", check)) continue;
                if (blockedImageLabel(html, end + 1, check)) continue;
                String json = Html.fromHtml(tag.substring(m + 4, close), Html.FROM_HTML_MODE_LEGACY).toString();
                String thumbnail = metadata(json, check);
                if (allowed(thumbnail)) urls.add(thumbnail);
            } catch (IOException | RuntimeException malformed) {
                // Ignore this result without logging any response content.
            }
        }
        return new ArrayList<>(urls);
    }

    // The source and its caption can arrive in either order. Never reuse a check across images.
    private static final class PhotoCheck {
        private final ImageHosts hosts;
        private boolean mixed, cue;

        PhotoCheck(ImageHosts hosts) { this.hosts = hosts; }

        boolean label(String text) {
            if (SearchTerms.blocked(text)) return true;
            cue |= SearchTerms.photoCue(text);
            return mixed && cue;
        }

        boolean source(String text, boolean required) {
            String address = SuggestiveHosts.address(text.trim());
            if (address == null) return required || label(text);
            SuggestiveHosts.Kind kind = hosts.classify(address);
            if (kind == SuggestiveHosts.Kind.BLOCK || SearchTerms.blocked(text)) return true;
            mixed |= kind == SuggestiveHosts.Kind.CONTEXT;
            // A word in a shop's hostname alone says nothing about an individual photo.
            Uri parsed = Uri.parse(address);
            cue |= SearchTerms.photoSourceCue(parsed.getEncodedPath(), parsed.getEncodedQuery());
            return mixed && cue;
        }
    }

    private static boolean blockedImageLabel(String html, int offset, PhotoCheck check) {
        // Keep each title attached to its own result, even if a neighbour is malformed.
        String card = html.substring(offset, Math.min(html.length(), offset + 16384));
        int stop = card.indexOf("</a>");
        if (stop < 0) stop = card.length();
        int next = card.indexOf("<a ");
        if (next >= 0) stop = Math.min(stop, next);
        int start = card.indexOf("<img ");
        if (start < 0 || start >= stop) return false;
        int end = card.indexOf('>', start);
        if (end < 0 || end >= stop) return true;
        String img = card.substring(start, end);
        return blockedAttribute(img, "alt", check) || blockedAttribute(img, "title", check)
                || blockedAttribute(img, "aria-label", check);
    }

    private static boolean blockedAttribute(String tag, String name, PhotoCheck check) {
        int index = tag.indexOf(" " + name + "=");
        if (index < 0) return false;
        int start = index + name.length() + 2;
        if (start >= tag.length()) return true;
        char quote = tag.charAt(start);
        if (quote != '"' && quote != '\'') return true;
        int end = tag.indexOf(quote, start + 1);
        if (end < 0) return true;
        String text = tag.substring(start + 1, end);
        if (text.contains("&")) text = Html.fromHtml(text, Html.FROM_HTML_MODE_LEGACY).toString();
        return check.label(text);
    }

    private static String metadata(String json, PhotoCheck check) throws IOException {
        String url = null;
        boolean caption = false;
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            reader.beginObject();
            while (reader.hasNext()) {
                String key = reader.nextName();
                if (reader.peek() != JsonToken.STRING) return null;
                String value = reader.nextString();
                if ("turl".equals(key)) {
                    if (url != null) return null;
                    url = value;
                } else if ("purl".equals(key) || "murl".equals(key)) {
                    if (check.source(value, true)) return null;
                } else if ("source".equals(key) || "s".equals(key)) {
                    if (check.source(value, false)) return null;
                } else if ("t".equals(key) || "desc".equals(key) || "title".equals(key)) {
                    if (check.label(value)) return null;
                    if (("t".equals(key) || "desc".equals(key)) && !value.trim().isEmpty()) caption = true;
                }
            }
            reader.endObject();
            return caption && reader.peek() == JsonToken.END_DOCUMENT ? url : null;
        }
    }

    /** Decode only small JPEGs and emit a fresh, single frame with no source metadata. */
    static byte[] jpeg(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length < 4 || bytes.length > MAX_JPEG
                || bytes[0] != (byte) 0xff || bytes[1] != (byte) 0xd8
                || bytes[bytes.length - 2] != (byte) 0xff || bytes[bytes.length - 1] != (byte) 0xd9)
            throw new IOException();
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        int w = bounds.outWidth, h = bounds.outHeight;
        if (!"image/jpeg".equals(bounds.outMimeType) || w < 32 || h < 32
                || w > 1600 || h > 1600 || w * h > 2_000_000) throw new IOException();
        Bitmap image = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        if (image == null) throw new IOException();
        Bitmap scaled = image;
        try {
            if (image.getWidth() != w || image.getHeight() != h) throw new IOException();
            int max = Math.max(w, h);
            if (max > SIDE) scaled = Bitmap.createScaledBitmap(image, w * SIDE / max, h * SIDE / max, true);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
                    || out.size() == 0 || out.size() > MAX_JPEG) throw new IOException();
            return out.toByteArray();
        } finally {
            if (scaled != image) scaled.recycle();
            image.recycle();
        }
    }
}
