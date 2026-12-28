package app.sitr.local;

import android.content.res.AssetManager;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 36})
public class ImageHostsTest {
    private static ImageHosts read(String content) throws IOException {
        return ImageHosts.read(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
    }

    @Test public void matchesHostsAndSubdomainsAtLabelBoundariesOnly() throws IOException {
        ImageHosts hosts = read("# fixture\n\nbad.example\nother.example\nxn--bcher-kva.example\n");
        assertTrue(hosts.blocked("https://bad.example/"));
        assertTrue(hosts.blocked("https://user:pass@a.b.BAD.Example.:443/img"));
        assertTrue(hosts.blocked("http://other.example?ref=ok.example"));
        assertTrue(hosts.blocked("https://bücher.example/"));
        assertFalse(hosts.blocked("https://notbad.example/"));
        assertFalse(hosts.blocked("https://bad.example.ok.example/"));
        assertFalse(hosts.blocked("https://bad.example@ok.example/bad.example?q=other.example"));
        assertFalse(hosts.blocked("https://ok.example/#https://bad.example"));
        assertTrue(hosts.blocked("not an address"));
    }

    @Test public void rejectsEmptyOrInvalidLists() {
        for (String invalid : new String[]{"", "# header\n", "no-dot", "bad..example",
                "https://bad.example", "z.example\na.example"})
            assertThrows(IOException.class, () -> read(invalid));
    }

    @Test public void galleryLoadsAndUsesTheBundledListOffline() throws IOException {
        AssetManager assets = RuntimeEnvironment.getApplication().getAssets();
        ImageHosts hosts = ImageHosts.load(assets);
        assertSame(hosts, ImageHosts.load(assets));
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                assets.open(ImageHosts.ASSET), StandardCharsets.UTF_8))) {
            String domain;
            do {
                domain = reader.readLine();
                assertNotNull(domain);
            } while (domain.startsWith("#") || domain.trim().isEmpty());
            assertTrue(hosts.blocked("https://img." + domain + "/photo"));
        }
        assertFalse(hosts.blocked("https://example.org/"));
    }
}
