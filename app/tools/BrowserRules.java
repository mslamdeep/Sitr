package app.sitr.local;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Compile the same URLBlocklist for Android, Windows and Linux. No browsing data is used. */
public final class BrowserRules {
    private static final int LIMIT = 1000;
    private static final String CONTROL = "google.com?q=sitr-word-check-731";

    static String encode(String term) {
        return URLEncoder.encode(term, StandardCharsets.UTF_8).replace("*", "%2A");
    }

    private static void query(Set<String> rules, String key, String term) {
        String value = encode(term);
        rules.add("*?" + key + "=" + value);
        if (value.contains("+")) rules.add("*?" + key + "=" + value.replace("+", "%20"));
    }

    static List<String> compile() {
        // '*' is only the hostname. Keep query values exact, especially hot, sex and nude.
        Set<String> rules = new LinkedHashSet<>();
        Set<String> terms = new LinkedHashSet<>(SearchTerms.phrases());
        terms.addAll(SearchTerms.exactOnly());
        terms.addAll(List.of("hot", "Hot", "HOT", "PORN", "Porn", "PORNO", "Porno", "SEX", "Sex",
                "XXX", "Xxx", "SEXY", "Sexy", "hot girl", "Hot Girls", "HOT GIRLS", "hot girls photos",
                "lingerie photoshoot", "women in lingerie", "نساء بملابس داخلية", "جلسات تصوير مثيرة",
                "بنات بلباس داخلي", "صور عراة", "بدون ملابس", "صور نساء عاريات", "عارية", "عاري", "عرايا"));
        List<String> priority = List.of("porn", "porno", "nude", "nudes", "naked", "nudity", "sexy", "nsfw",
                "erotic", "xxx", "hot", "hot girls", "hot girl", "sexy hot girls", "sexy girls", "nude photos",
                "nude girls", "hot women", "lingerie", "boudoir", "bikini", "topless", "underwear",
                "عري", "عراة", "عاريات", "صور عارية", "صور عري", "نساء عاريات", "صور مثيرة", "سكس", "اباحي",
                "إباحي", "ملابس داخلية", "بكيني", "بيكيني", "ביקיני", "עירום", "פורנו");
        terms.addAll(priority);
        terms.addAll(SearchTerms.photoQueries());
        for (String term : terms) rules.add("*?q=" + encode(term));
        for (String term : priority)
            for (String key : List.of("q", "query", "search")) query(rules, key, term);

        // Path filters are case-sensitive prefixes. Use intents under photo/tag/search
        // routes instead of banning a stock site or terms such as /hot or /sex.
        List<String> paths = List.of("photos", "images", "search", "tag", "tags", "gallery", "videos",
                "category", "pictures", "photo");
        List<String> slugs = List.of("sexy", "hot-girl", "hot-women", "hot-model", "hot%20girl",
                "nude", "naked", "nudity", "porn", "erotic", "nsfw", "lingerie", "bikini", "topless",
                "boudoir", "underwear", "sex-video", "xxx");
        for (String path : paths) {
            for (String slug : slugs) {
                // Do not turn /search/porn-addiction-help into a blocked search.
                if (path.equals("search") && slug.equals("porn")) {
                    for (String suffix : List.of("porn/", "porno/", "porn-video", "porn%20video"))
                        rules.add("*/search/" + suffix);
                } else rules.add("*/" + path + "/" + slug);
            }
        }
        for (String slug : List.of("porn/", "porno/", "nudes/", "nsfw/", "sexy-hot-", "hot-girls",
                "sexy-girl", "naked-girl", "nude-photo", "naked-women", "sex-videos", "xxx-videos"))
            rules.add("*/" + slug);
        for (String path : List.of("s/photos", "free-photos-vectors", "stock-photos"))
            for (String slug : List.of("sexy", "hot-girl", "nude", "naked", "nudity", "porn", "lingerie", "bikini"))
                rules.add("*/" + path + "/" + slug);
        for (String path : List.of("photos", "images", "search", "tag", "صور", "بحث"))
            for (String slug : List.of("عري", "عراة", "عاريات", "عارية", "نساء-عاريات", "بنات-عاريات",
                    "صور-عارية", "بدون-ملابس", "سكس", "اباحي", "إباحي"))
                rules.add("*/" + encode(path) + "/" + encode(slug));

        // Stock image sites use ?format=search&term=... as well as q/query/search.
        // Spend the last 31 slots on exact searches, never a term=hot* prefix.
        // Keep the most common s/text/keyword rules and the entire original core.
        for (String term : List.of("porn", "porno", "nude"))
            for (String key : List.of("s", "text", "keyword")) query(rules, key, term);
        for (String term : List.of("porn", "porno", "nude", "naked", "nudity", "sexy", "nsfw", "xxx",
                "hot", "lingerie", "bikini", "عري", "hot girls", "hot girl", "sexy hot girls",
                "hot women", "صور عارية"))
            query(rules, "term", term);
        if (rules.size() >= LIMIT) throw new IllegalStateException("Too many required URL filters: " + rules.size());

        // Fill remaining slots deterministically. New mandatory entries must never
        // be dropped silently, and the neutral browser test always occupies slot 1000.
        Set<String> optional = new LinkedHashSet<>();
        for (String term : priority)
            for (String key : List.of("s", "text", "keyword")) query(optional, key, term);
        for (String term : terms) query(optional, "q", term);
        for (String term : terms) query(optional, "query", term);
        for (String rule : optional) {
            if (rules.size() == LIMIT - 1) break;
            rules.add(rule);
        }
        rules.add(CONTROL);
        if (rules.size() != LIMIT) throw new IllegalStateException("Incomplete browser filters");
        return List.copyOf(rules);
    }

    public static void main(String[] args) throws Exception {
        Path target = Path.of(args[0]);
        Files.createDirectories(target.getParent());
        Files.write(target, (String.join("\n", compile()) + "\n").getBytes(StandardCharsets.US_ASCII));
    }
}
