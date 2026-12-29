package app.sitr.local;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 36})
public class ImageResultsTest {
    private static final String THUMB =
            "https://ts2.mm.bing.net/th?id=OIP.KLiRQ8L3f13UXKnrlI1lhAHaE8&pid=15.1";

    @Test public void checksQueryBeforeNetworkAndEncodesItAsOneParameter() throws IOException {
        for (String query : new String[]{null, "", "   ", "a".repeat(401), "صور إباحية", "p.o.r.n"}) {
            assertThrows(IOException.class, () -> ImageResults.endpoint(query));
        }
        String query = "زهور &adlt=off#test";
        Uri uri = Uri.parse(ImageResults.endpoint(" " + query + " "));
        assertEquals("https", uri.getScheme());
        assertEquals("www.bing.com", uri.getHost());
        assertEquals("/images/search", uri.getPath());
        assertEquals(Collections.singletonList("strict"), uri.getQueryParameters("adlt"));
        assertEquals(query, uri.getQueryParameter("q"));
        assertNull(uri.getFragment());
    }

    @Test public void onlyExactThumbnailAddressesAreFetchable() {
        for (int i = 1; i <= 4; i++) assertTrue(ImageResults.allowed(THUMB.replace("ts2", "ts" + i)));
        for (String url : new String[]{null, "", THUMB.replace("https:", "http:"),
                THUMB.replace("ts2", "ts0"), THUMB.replace(".net/", ".net.example/"),
                THUMB.replace(".net/", ".net:443/"), THUMB.replace(".net/", ".net@evil.example/"),
                THUMB.replace("OIP.", "OIP.%2f"), THUMB.replace("15.1", "15x1"),
                THUMB + "#test", THUMB + "&url=https://example.org", THUMB + "\n"}) {
            assertFalse(ImageResults.allowed(url));
        }
        assertThrows(IOException.class, () -> ImageResults.thumbnail("https://example.org/test.jpg"));
    }

    private static String tag(String json) {
        return "<a aria-label=\"flower\" class=\"iusc\" style=\"height:111px\" m=\""
                + json.replace("&", "&amp;").replace("\"", "&quot;")
                + "\" href=\"https://example.org\">link</a>";
    }

    private static String record(String url, String fields) {
        return tag("{\"turl\":\"" + url + "\"," + fields + "}");
    }

    @Test public void rejectsBothBlockedSourceFieldsBeforeReturningAnyThumbnail() throws IOException {
        ImageHosts hosts = ImageHosts.read(new ByteArrayInputStream(
                "blocked.example\n".getBytes(StandardCharsets.UTF_8)));
        for (String key : new String[]{"purl", "murl"}) {
            String fields = "\"t\":\"flower\",\"" + key + "\":\"";
            String rejected = record(THUMB, fields + "https://img.blocked.example/photo\"");
            String accepted = record(THUMB, fields + "https://example.org/blocked.example?q=blocked.example\"");
            assertTrue(ImageResults.parse(rejected, hosts).isEmpty());
            assertEquals(Collections.singletonList(THUMB), ImageResults.parse(accepted, hosts));
        }
    }

    @Test public void combinesSourceAndCaptionInEitherOrderForOnePhotoOnly() throws IOException {
        ImageHosts hosts = ImageHosts.load(RuntimeEnvironment.getApplication().getAssets());
        assertThrows(IOException.class, () -> ImageResults.search("cdn.microbikini.co", hosts));
        assertThrows(IOException.class, () -> ImageResults.search("https://unsplash.com/photos/lingerie", hosts));
        String mixed = "\"purl\":\"https://images.unsplash.com/photos/ok\"";
        String weak = "\"t\":\"Collection of lace underwear\"";
        String flower = record(THUMB, "\"t\":\"flower\"," + mixed);
        for (String result : new String[]{
                record(THUMB, weak + "," + mixed), record(THUMB, mixed + "," + weak),
                record(THUMB, weak + ",\"source\":\"istockphoto.com\""),
                record(THUMB, "\"t\":\"flower\",\"purl\":\"https://www.magnific.com/search?query=bikini\""),
                record(THUMB, "\"t\":\"flower\",\"murl\":\"https://gallery.example/search?query=nude+portrait\""),
                record(THUMB, "\"t\":\"تصوير عاري\",\"source\":\"gallery.example\""),
                record(THUMB, "\"t\":\"Naked woman in the garden\",\"source\":\"gallery.example\""),
                record(THUMB, "\"t\":\"flower\",\"murl\":\"https://pexels.com/images/%256cingerie/collection\""),
                record(THUMB, "\"t\":\"flower\",\"purl\":\"https://cdn.microbikini.co/photo\""),
                flower.replace("link</a>", "<img alt='lace underwear collection'></a>"),
                flower.replace("aria-label=\"flower\"", "aria-label=\"مجموعة ملابس داخلية\"")}) {
            assertTrue(result, ImageResults.parse(result, hosts).isEmpty());
            assertEquals(Collections.singletonList(THUMB), ImageResults.parse(result + flower, hosts));
        }
        for (String result : new String[]{flower, record(THUMB, "\"t\":\"underwear size guide\"," + mixed),
                record(THUMB, "\"t\":\"The naked eye\",\"purl\":\"https://magnific.com/?query=flowers&ref=bikini\""),
                record(THUMB, weak + "," + mixed.replace("unsplash.com", "unsplash.com.example.org"))})
            assertEquals(result, Collections.singletonList(THUMB), ImageResults.parse(result, hosts));
    }

    @Test public void returnsOnlyDeduplicatedThumbnailsAndSkipsMalformedOrUnsafeRecords() {
        String safe = record(THUMB, "\"t\":\"زهرة\",\"desc\":\"Sunflower & bees\","
                + "\"murl\":\"https://example.org/test.jpg\",\"purl\":\"https://example.org/\"");
        String malformed = tag("{") + tag("{\"turl\":[]}") + record(THUMB, "\"title\":\"no caption\"")
                + record(THUMB, "\"t\":\"flower\",\"turl\":\"" + THUMB + "\"")
                + record("https://example.org/other.jpg", "\"t\":\"flower\"")
                + safe.replace("class=\"iusc\"", "class=\"other\"");
        assertTrue(ImageResults.parse(malformed).isEmpty());
        assertEquals(Collections.singletonList(THUMB), ImageResults.parse(malformed + safe + safe));
        for (String field : new String[]{"t", "desc", "title", "source", "s", "purl", "murl"}) {
            String caption = field.equals("t") ? "\"desc\":\"flowers\"" : "\"t\":\"flowers\"";
            String unsafe = field.endsWith("url") ? "https://example.org/porn/test" : "صور إباحية";
            String result = record(THUMB, caption + ",\"" + field + "\":\"" + unsafe + "\"");
            assertTrue(field, ImageResults.parse(result).isEmpty());
        }
    }

    @Test public void filtersImageTitlesAndDescriptionsEvenWhenTheOtherCaptionIsNeutral() {
        for (String caption : new String[]{
                "Hot Model Pictures | Download Free", "Hotties tag me in your hot girl swim pic",
                "Best 500+ Hot Images [HD] | Download", "Sexy hot women Images - Free",
                "Sexy & Bold Hot Girls Gallery", "Hot & Sexy Girls: Brunettes 1-",
                "Hot girls Photos - Download Free High-", "صور بنات هوت", "موديلز هوت", "صور بكيني"
        }) {
            // record() encodes each ampersand as &amp; in the HTML attribute.
            String title = record(THUMB, "\"t\":\"" + caption + "\",\"desc\":\"Photo\"");
            String description = record(THUMB, "\"t\":\"Photo\",\"desc\":\"" + caption + "\"");
            assertTrue("title " + caption, ImageResults.parse(title).isEmpty());
            assertTrue("description " + caption, ImageResults.parse(description).isEmpty());
        }
    }

    @Test public void checksTheAccessibleLabelEvenWhenMetadataIsNeutral() {
        String neutral = record(THUMB, "\"t\":\"Photo\",\"desc\":\"Gallery\"");
        String unsafe = neutral.replace("aria-label=\"flower\"",
                "aria-label=\"Hot &amp; Sexy Girls: Brunettes 1-\"");
        assertTrue(ImageResults.parse(unsafe).isEmpty());
        assertEquals(Collections.singletonList(THUMB), ImageResults.parse(neutral));
    }

    @Test public void onlyTheResultWithAnUnsafeImageLabelIsRemoved() {
        String safe = record(THUMB, "\"t\":\"Flowers\"");
        for(String attribute : new String[]{"alt","title","aria-label"}) {
            String other = safe.replace("OIP.", "OIP.x")
                    .replace(">link</a>", "><img "+attribute+"='Hot Model Pictures | Download Free'></a>");
            assertEquals(attribute, Collections.singletonList(THUMB), ImageResults.parse(safe + other));
            assertEquals(attribute, Collections.singletonList(THUMB), ImageResults.parse(other + safe));
        }
    }

    @Test public void keepsOrdinaryCaptionsIncludingUnrelatedUsesOfHotAndModel() {
        for (String caption : new String[]{
                "HOT - YouTube", "HOT – ויקיפדיה", "hot chocolate", "hot springs",
                "hot air balloon", "hot weather", "hot model railway", "flower images"
        }) {
            String result = record(THUMB, "\"t\":\"" + caption + "\",\"desc\":\"Photo\"")
                    .replace("aria-label=\"flower\"", "aria-label=\"" + caption + "\"");
            assertEquals(caption, Collections.singletonList(THUMB), ImageResults.parse(result));
        }
    }

    @Test public void limitsPageToTwentyFourUniqueResults() {
        StringBuilder page = new StringBuilder();
        for (int i = 0; i < 30; i++) {
            page.append(record(THUMB.replace("OIP.", "OIP." + i), "\"t\":\"flower\""));
        }
        assertEquals(24, ImageResults.parse(page.toString()).size());
    }

    private static byte[] bitmap(int width, int height, Bitmap.CompressFormat format) {
        Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            image.eraseColor(0xffffcc00);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            assertTrue(image.compress(format, 90, out));
            return out.toByteArray();
        } finally {
            image.recycle();
        }
    }

    private static BitmapFactory.Options dimensions(byte[] bytes) {
        assertTrue(bytes.length > 0 && bytes.length <= 256 * 1024);
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        assertEquals("image/jpeg", opts.outMimeType);
        return opts;
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test public void scalesJpegAndRejectsOtherFormatsBadDataAndExtremeDimensions() throws IOException {
        BitmapFactory.Options opts = dimensions(ImageResults.jpeg(bitmap(400, 800, Bitmap.CompressFormat.JPEG)));
        assertEquals(240, opts.outWidth);
        assertEquals(480, opts.outHeight);
        for (byte[] data : new byte[][]{null, new byte[0], new byte[256 * 1024 + 1],
                {(byte) 0xff, (byte) 0xd8, 0, (byte) 0xff, (byte) 0xd9},
                bitmap(64, 64, Bitmap.CompressFormat.PNG), bitmap(16, 80, Bitmap.CompressFormat.JPEG),
                bitmap(1601, 80, Bitmap.CompressFormat.JPEG)}) {
            assertThrows(IOException.class, () -> ImageResults.jpeg(data));
        }
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test @Config(sdk = 36) public void optionalLiveSunflowers() throws IOException {
        Assume.assumeTrue("yes".equals(System.getenv("SITR_LIVE_IMAGES")));
        List<String> urls = ImageResults.search("sunflowers",
                ImageHosts.load(RuntimeEnvironment.getApplication().getAssets()));
        assertFalse(urls.isEmpty());
        assertTrue(urls.size() <= 24);
        for (String url : urls) assertTrue(ImageResults.allowed(url));
        BitmapFactory.Options opts = dimensions(ImageResults.thumbnail(urls.get(0)));
        assertTrue(opts.outWidth > 0 && opts.outWidth <= 480);
        assertTrue(opts.outHeight > 0 && opts.outHeight <= 480);
    }
}
