package app.sitr.local;

import android.content.res.AssetManager;
import android.net.Uri;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Metadata about sources, never a network request. Only dedicated sites are DNS rules. */
final class SuggestiveHosts {
    enum Kind { OTHER, CONTEXT, BLOCK }
    private static final String ASSET = "vision/suggestive.hosts";
    private static final String LABEL = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";
    private static final Pattern HOST = Pattern.compile(LABEL + "(?:\\." + LABEL + ")+");
    private static SuggestiveHosts bundled;
    private final Map<String, Kind> sites = new HashMap<>();

    private SuggestiveHosts() {}

    static synchronized SuggestiveHosts load(AssetManager assets) throws IOException {
        if (bundled == null) bundled = read(assets.open(ASSET));
        return bundled;
    }

    static SuggestiveHosts read(InputStream input) throws IOException {
        SuggestiveHosts rules = new SuggestiveHosts();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.US_ASCII))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                Kind kind;
                if (line.startsWith("block ")) kind = Kind.BLOCK;
                else if (line.startsWith("context ")) kind = Kind.CONTEXT;
                else throw new IOException("Unknown site rule");
                String domain = line.substring(line.indexOf(' ') + 1);
                if (domain.length() > 253 || !HOST.matcher(domain).matches()
                        || rules.sites.put(domain, kind) != null) throw new IOException("Invalid site rule");
            }
        }
        if (rules.sites.isEmpty()) throw new IOException("Missing site rules");
        return rules;
    }

    Kind classify(String host) {
        if (host == null || host.isEmpty() || host.length() > 254) return Kind.OTHER;
        host = host.toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        if (!HOST.matcher(host).matches()) return Kind.OTHER;
        for (int start = 0; ; ) {
            Kind kind = sites.get(host.substring(start));
            if (kind != null) return kind;
            int dot = host.indexOf('.', start);
            if (dot < 0) return Kind.OTHER;
            start = dot + 1;
        }
    }

    boolean blocksDomain(String host) {
        return classify(host) == Kind.BLOCK;
    }

    // Only treat a pasted address as a source. Mentions inside other queries are ordinary text.
    static String address(String input) {
        if (input == null || input.indexOf('.') < 1) return null;
        for (int i = 0; i < input.length(); i++) if (Character.isWhitespace(input.charAt(i))) return null;
        if (input.startsWith("//")) return "https:" + input;
        if (input.regionMatches(true, 0, "https://", 0, 8)
                || input.regionMatches(true, 0, "http://", 0, 7)) return input;
        return input.contains("://") ? null : "https://" + input;
    }

    static boolean blockedAddress(AssetManager assets, String query) {
        String url = address(query);
        if (url == null) return false;
        Uri parsed = Uri.parse(url);
        try {
            Kind kind = load(assets).classify(parsed.getHost());
            return kind == Kind.BLOCK || (kind == Kind.CONTEXT &&
                    SearchTerms.photoSourceCue(parsed.getEncodedPath(), parsed.getEncodedQuery()));
        } catch (IOException unavailable) {
            return true;
        }
    }
}
