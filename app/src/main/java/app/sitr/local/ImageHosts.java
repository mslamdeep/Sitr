package app.sitr.local;

import android.content.res.AssetManager;
import android.net.Uri;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.IDN;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Local source metadata only. Never resolve a host or visit the original URL. */
final class ImageHosts {
    static final String ASSET = "vision/blocked.hosts";
    static final ImageHosts EMPTY = new ImageHosts(Collections.emptyList(), null);
    private static final Pattern DOMAIN = Pattern.compile("[a-z0-9-]+(?:\\.[a-z0-9-]+)+");
    private static ImageHosts bundled;
    private final List<String> domains;
    private final SuggestiveHosts sources;

    private ImageHosts(List<String> domains, SuggestiveHosts sources) {
        this.domains = domains;
        this.sources = sources;
    }

    // Called from the gallery's request worker. Cache only the bundled domain names.
    static synchronized ImageHosts load(AssetManager assets) throws IOException {
        if (bundled == null) bundled = new ImageHosts(readDomains(assets.open(ASSET)), SuggestiveHosts.load(assets));
        return bundled;
    }

    static ImageHosts read(InputStream input) throws IOException {
        return new ImageHosts(readDomains(input), null);
    }

    private static List<String> readDomains(InputStream input) throws IOException {
        List<String> domains = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(input, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                if (line.length() > 253 || !DOMAIN.matcher(line).matches()
                        || (!domains.isEmpty() && domains.get(domains.size() - 1).compareTo(line) > 0))
                    throw new IOException();
                domains.add(line);
            }
        }
        if (domains.isEmpty()) throw new IOException();
        return domains;
    }

    boolean blocked(String address) {
        return classify(address) == SuggestiveHosts.Kind.BLOCK;
    }

    SuggestiveHosts.Kind classify(String address) {
        String host = Uri.parse(address).getHost();
        if (host == null || host.isEmpty()) return SuggestiveHosts.Kind.BLOCK;
        try {
            host = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException invalid) {
            return SuggestiveHosts.Kind.BLOCK;
        }
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        if (host.isEmpty() || host.length() > 253) return SuggestiveHosts.Kind.BLOCK;
        for (int start = 0; ; ) {
            if (Collections.binarySearch(domains, host.substring(start)) >= 0) return SuggestiveHosts.Kind.BLOCK;
            int dot = host.indexOf('.', start);
            if (dot < 0) return sources == null ? SuggestiveHosts.Kind.OTHER : sources.classify(host);
            start = dot + 1;
        }
    }
}
