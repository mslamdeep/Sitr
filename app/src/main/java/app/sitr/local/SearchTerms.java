package app.sitr.local;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Local search terms. Never store a query or match against unrelated URL fields. */
final class SearchTerms {
    private SearchTerms() {}

    private static final List<String> PHRASES = Collections.unmodifiableList(Arrays.asList(
            // Direct requests and common spellings. Keep orthographic variants for exact URL rules.
            "porn", "porno", "سكس", "اباحي", "إباحي", "اباحية", "إباحية", "اباحيه",
            "الإباحية", "الاباحية", "الاباحيه", "بورن", "بورنو", "פורנו", "پورن",
            "إباحيات", "اباحيات", "سكسية", "سكسيه", "سكس مترجم", "سكس مصري", "سكس اجنبي",
            "أفلام للكبار", "افلام للكبار", "صور خليعة",
            "pornhub", "xvideos", "xnxx", "xhamster", "hentai", "pornography", "pornographic",
            "xxx videos", "xxx movies", "sex videos", "sex video", "sex movies", "sex clips",
            "nude photos", "nude pictures", "nude pics", "nudes", "porn videos", "free porn",
            "hardcore porn", "erotic videos", "erotic movies", "hot girls", "sexy photos",
            "xvideo", "youporn", "redtube", "spankbang", "tube8", "pornhd", "xhamsterlive", "porn0",
            "onlyfans leaks", "rule34", "chaturbate", "stripchat", "livejasmin", "camgirls",
            "p0rn", "p0rno", "pr0n", "p0rnhub", "s3x videos", "sexcam", "sextape",
            "السكس", "سكسي", "سکسی", "سكسى", "افلام سكس",
            "صور سكس", "فيديو سكس", "مقاطع سكس", "سكس عربي", "افلام اباحية", "أفلام إباحية",
            "صور اباحية", "فيديوهات اباحية", "مقاطع اباحية", "مواقع اباحية", "افلام للكبار فقط",
            "البورن", "البورنو", "بورن هاب", "بورنهاب", "اكس فيديوز", "اكس ان اكس اكس",
            "اكس اكس اكس", "اكس هامستر", "هنتاي", "هينتاي", "نياكة", "افلام نيك",
            "مقاطع نيك", "نودز", "اونلي فانز تسريبات",
            // Pair ambiguous words with the sought media or action, rather than blocking them alone.
            "صور جنسية", "صور جنسيه", "فيديو جنسي", "فيديوهات جنسية", "افلام جنسية", "مقاطع جنسية",
            "مشاهد جنسية", "لقطات جنسية", "قصص جنسية", "روايات جنسية", "شات جنسي", "دردشة جنسية",
            "صور عارية", "صور عاريه", "صور عراة", "صور عري", "نساء عاريات", "بنات عاريات",
            "رجال عراة", "صور عاريات", "بنات بدون ملابس", "نساء بدون ملابس", "صور بدون ملابس",
            "فيديو عاري", "فيديوهات عري", "مقاطع عري", "مشاهد عري", "مشاهد تعري", "رقص عاري",
            "صور مثيرة", "صور مثيره", "صور مغرية", "صور مغريه", "صور فاضحة", "صور ساخنة",
            "صور جريئة", "مشاهد مثيرة", "مشاهد ساخنة", "مشاهد جريئة", "لقطات ساخنة",
            "مقاطع ساخنة", "افلام ساخنة", "افلام ساخنه", "افلام جريئة", "روايات ساخنة",
            "قصص ساخنة", "قصص للكبار فقط", "رقص مثير", "رقص مغري", "رقص فاضح",
            "رقص بملابس داخلية", "بنات بملابس داخلية", "صور بملابس داخلية", "ملابس داخلية مثيرة",
            "صور بنات مثيرة", "صور بنات ساخنة", "صور بنات مغرية", "بنات مثيرات", "نساء مثيرات",
            "بنات سكسي", "شات ساخن", "كام ساخنة", "مشاهد حميمة", "مقاطع حميمة", "فضائح جنسية",
            "تسريبات عارية", "مشاهد مخلة", "مقاطع مخلة", "مشاهد خادشة", "فيلم للكبار فقط",
            "فيديو للكبار فقط", "صور للكبار فقط", "كرتون للكبار فقط", "افلام للكبار مترجمة",
            // English image and video searches.
            "xxx pics", "xxx images", "xxx photos", "xxx video", "xxx movie", "xxx tube",
            "xxx games", "adult videos", "adult video", "adult movies", "adult films", "adult websites",
            "adult content", "adult webcam", "adult chat", "adult comics",
            "sex pictures", "sex pics", "sex photos", "sex images", "sex film", "sex movie",
            "sex scene", "sex scenes", "sex stories", "sex games", "sex chat", "live sex", "hot sex",
            "sexy pictures", "sexy pics", "sexy images", "sexy girls", "sexy women", "sexy video",
            "sexy videos", "sexy dance", "hot pics", "hot women", "hot scenes", "steamy scenes",
            "nude women", "nude girls", "nude models", "nude images", "nude videos", "nude scenes",
            "naked girls", "naked women", "naked men", "naked pics", "naked photos", "naked videos",
            "leaked nudes", "erotic photos", "erotic pictures", "erotic images", "erotic stories",
            "erotic comics", "erotica", "striptease", "nsfw images", "nsfw pics", "nsfw videos",
            // Hebrew, Persian and Urdu.
            "פורנוגרפיה", "פורנוגרפי", "סרטי סקס", "סרטוני סקס", "סרטון סקס", "תמונות סקס",
            "סקס חינם", "סקס לייב", "סרטים למבוגרים", "תמונות עירום", "סרטוני עירום",
            "נשים עירומות", "בחורות עירומות", "תמונות סקסיות", "סרטים אירוטיים", "תמונות אירוטיות",
            "סיפורי סקס", "פורנהאב", "הנטאי", "پورنو", "پورنوگرافی", "سکس", "فیلم سکسی",
            "فیلم مستهجن", "عکس لخت", "عکس برهنه", "عکس سکسی", "سیکسی ویڈیو", "فحش ویڈیو", "فحش تصاویر",
            // Other common search languages.
            "pornô", "pornografia", "pornografía", "pornographie", "pornografik", "pornografico",
            "videos sexuales", "videos de sexo", "fotos desnudas", "mujeres desnudas", "películas eróticas",
            "vídeos de sexo", "mulheres nuas", "fotos de nudez", "filmes eróticos", "film érotique",
            "femmes nues", "photos nues", "vidéos de sexe", "sexfilme", "nackte frauen", "sexbilder",
            "donne nude", "film erotici", "seks video", "seks filmleri", "çıplak kadınlar",
            "порно", "порнография", "секс видео", "голые девушки", "эротические фильмы",
            "अश्लील वीडियो", "पोर्न", "सेक्स वीडियो", "色情影片", "成人视频", "ポルノ", "야동"
    ));

    /** Stable, literal phrases for policy export. These are not regular expressions. */
    static List<String> phrases() { return PHRASES; }

    // Never export these as prefixes; longer medical or educational questions are valid.
    private static final List<String> EXACT = Collections.unmodifiableList(Arrays.asList(
            "sex", "sexy", "xxx", "סקס", "sexo", "nude", "naked", "nsfw", "erotic", "عري", "عراة", "عاريات"));
    static List<String> exactOnly() { return EXACT; }

    // Ambiguous words are restricted as complete searches, not as substrings of
    // unrelated titles such as "hot weather", "HOT - YouTube" or "snapshot".
    static final String HOT_QUERY = "hot";
    private static final String[] PHOTO_EXACT = {
            HOT_QUERY, "هوت", "hottie", "hotties", "hot model", "hot models",
            "hot photo", "hot picture", "hot pic", "hot gallery", "hot female",
            "lingerie", "boudoir", "pinup girls", "sexy lady", "hot babes",
            "لانجري", "لانجيري", "لانجري نسائي", "صور ملابس داخلية"
    };

    // The in-app matcher sees the full caption, also when it is only one part
    // of a longer title. Browser URL filters have separate, exact query limits.
    private static final String[] PHOTO_PHRASES = {
            "nude woman", "nude man", "nude men", "nude model", "nude portrait", "nude portraits",
            "nude photography", "nude photoshoot", "nude gallery", "full frontal nudity",
            "naked woman", "naked man", "naked model", "naked models", "naked pictures",
            "naked images", "naked gallery", "topless woman", "topless women", "topless photos",
            "امرأة عارية", "فتاة عارية", "رجل عار", "عارضات عاريات", "عارضة عارية",
            "تصوير عاري", "تصوير عراة", "جلسات تصوير عارية", "معرض صور عارية", "صور تعري",
            "hot images", "hot pictures", "hot photos", "hot model pictures", "hot model images",
            "hot model photos", "hot model pics", "hot models gallery", "hot models pictures",
            "hot girl", "hot woman", "hot ladies", "hot females", "hot bikini", "hot swimwear",
            "hot and sexy", "sexy and bold", "sexy hot", "sexy model", "sexy models",
            "sexy girl", "sexy woman", "sexy bikini", "sexy lingerie", "sexy swimwear",
            "bikini models", "bikini model", "bikini girls", "bikini women", "bikini babes",
            "lingerie models", "lingerie model", "hotties gallery", "hotties tag me",
            "صور هوت", "بنات هوت", "نساء هوت", "موديل هوت", "موديلز هوت",
            "صور بكيني", "صور بيكيني", "بنات بكيني", "بنات بيكيني",
            "صور بنات بملابس داخلية", "صور موديلات مثيرة", "بنات بالمايوه", "نساء بالمايوه",
            "hot chick", "hot chicks", "hot babe", "hot models photos", "hot girls photos",
            "hottest girls", "hottest women", "sexy ladies", "sexy portraits", "sexy photography",
            "sexy photoshoot", "sexy shoots", "sexy poses", "sexy outfits", "sexy stock photos",
            "lingerie photoshoot", "lingerie shoot", "lingerie photography", "lingerie portraits",
            "lingerie pictures", "lingerie images", "lingerie gallery", "lingerie poses",
            "lingerie photos", "lingerie videos", "lingerie try on", "lingerie haul",
            "women in lingerie", "woman in lingerie", "girls in lingerie", "girl in lingerie",
            "models in lingerie", "model in lingerie", "lingerie girls", "lingerie women",
            "underwear models", "underwear model", "underwear shoot", "underwear photoshoot",
            "women in underwear", "woman in underwear", "girls in underwear", "girl in underwear",
            "women in their underwear", "women in bikinis", "bikini photoshoot", "bikini gallery",
            "bikini try on", "swimsuit models", "swimwear models", "swimsuit photoshoot",
            "boudoir photos", "boudoir shoot", "boudoir photography", "boudoir portraits",
            "boudoir photoshoot", "boudoir poses", "sensual photography", "sensual portraits",
            "sensual photoshoot", "sensual photos", "erotic photoshoot", "erotic photography",
            "erotic poses", "glamour models", "seductive poses", "seductive photos",
            "جلسات تصوير جنسية", "جلسة تصوير جنسية", "تصوير مثير", "تصوير مغري", "تصوير إيحائية",
            "بنات بملابس داخلية", "امرأة بلباس داخلي", "عارضات بملابس داخلية", "نساء باللباس الداخلي",
            "تصوير مثيرة", "تصوير جريئة", "تصوير ساخنة", "تصوير إغرائي", "صور إغراء",
            "صور نساء مثيرة", "صور نساء ساخنة", "صور نساء مغرية", "نساء ساخنات",
            "نساء بملابس داخلية", "نساء بالملابس الداخلية", "نساء بلباس داخلي", "امرأة بملابس داخلية",
            "بنات بالملابس الداخلية", "بنات بلباس داخلي", "بنات بلبس داخلي", "نساء بلبس داخلي",
            "بنات ملابس داخلية", "نساء ملابس داخلية", "عارضات ملابس داخلية", "موديلات ملابس داخلية",
            "تصوير بملابس داخلية", "تصوير بالملابس الداخلية", "تصوير ملابس داخلية", "تصوير بلباس داخلي",
            "صور لانجري", "صور لانجيري", "تصوير لانجري", "بنات لانجري", "نساء باللانجري",
            "نساء بالبيكيني", "نساء بكيني", "نساء بيكيني", "عارضات بيكيني", "بنات بالبيكيني",
            "נשים בהלבשה תחתונה", "צילומי בודואר", "דוגמניות בביקיני", "תמונות לוהטות",
            "fotos en lencería", "modelos en lencería", "fotos sensuais", "mulheres de lingerie",
            "photos en lingerie", "femmes en lingerie", "dessous fotoshooting", "iç çamaşırlı kadınlar"
    };

    static List<String> photoQueries() {
        List<String> terms = new java.util.ArrayList<>(Arrays.asList(PHOTO_PHRASES));
        Collections.addAll(terms, PHOTO_EXACT);
        return terms;
    }

    // These weaker signals only apply to an individual image from a mixed source.
    private static final String[] PHOTO_CONTEXT = {
            "lingerie", "boudoir", "bikini", "bikinis", "underwear", "thong", "cleavage",
            "sensual", "seductive", "sexy", "pinup", "pin up girls", "erotica", "topless",
            "ملابس داخلية", "لباس داخلي", "بملابس داخلية", "بالملابس الداخلية", "بلباس داخلي",
            "لانجيري", "لانجري", "باللانجري", "بيكيني", "بكيني",
            "إغراء", "إيحائية", "مغريات", "הלבשה תחתונה", "ביקיני", "lencería", "biquíni"
    };
    private static final String[] PHOTO_NEUTRAL = {
            "size chart", "size guide", "sewing pattern", "washing instructions",
            "جدول المقاسات", "دليل المقاسات", "طريقة الخياطة", "تعليمات الغسيل"
    };

    private static final Set<String> KEYS = new HashSet<>();
    private static final Set<String> EXACT_KEYS = new HashSet<>();
    private static final Set<String> SUPPORT = new HashSet<>();
    private static final Set<String> CONTEXT = new HashSet<>(), NEUTRAL = new HashSet<>();
    private static final int MAX_KEY;

    static {
        for (String term : PHOTO_CONTEXT) CONTEXT.add(" " + normalize(term) + " ");
        for (String term : PHOTO_NEUTRAL) NEUTRAL.add(" " + normalize(term) + " ");
        for (String term : EXACT) EXACT_KEYS.add(String.join("", words(normalize(term))));
        for (String term : PHOTO_EXACT) EXACT_KEYS.add(String.join("", words(normalize(term))));
        int longest = 0;
        List<String> all = new java.util.ArrayList<>(PHRASES);
        Collections.addAll(all, PHOTO_PHRASES);
        for (String phrase : all) {
            String key = String.join("", words(normalize(phrase)));
            KEYS.add(key);
            longest = Math.max(longest, key.length());
        }
        MAX_KEY = longest;
        // Exact requests for help only. Appending a new search must not bypass the filter.
        for (String help : new String[] {
                "علاج إدمان الإباحية", "علاج إدمان المواقع الإباحية", "أضرار الإباحية", "أضرار المواقع الإباحية",
                "كيف أتخلص من إدمان الإباحية", "التخلص من إدمان الإباحية", "الإقلاع عن الإباحية",
                "حجب الإباحية", "حجب المواقع الإباحية", "كيفية حجب المواقع الإباحية", "كيف أحجب المواقع الإباحية",
                "porn addiction", "porn addiction help", "porn addiction treatment", "pornography addiction",
                "quit porn", "how to quit porn", "block porn", "how to block porn", "porn blocker",
                "גמילה מפורנו", "חסימת פורנו", "ترک اعتیاد به پورن"
        }) SUPPORT.add(normalize(help));
    }

    // The search field accepts 400 characters. Leave room for URL-encoded pasted text.
    private static final int MAX_INPUT = 4096;
    private static final Pattern SEARCH_URL = Pattern.compile(
            "^(?:(?:https?:)?//)?((?:[a-z0-9_-]+\\.){1,126}[a-z0-9_-]+(?::\\d+)?)(/[^?#\\s]*)?"
                    + "(?:[?#]([^#]*))?(?:#.*)?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SEARCH_FIELD = Pattern.compile(
            "q|query|search|search_query|keywords?|term|tags?|text", Pattern.CASE_INSENSITIVE);
    private static final Pattern MEDIA_PATH = Pattern.compile(
            "(?:^|/)(?:photos?|images?|gallery|search|tags?)/([^/]+)/?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern LITERAL_PERCENT = Pattern.compile("%(?![0-9a-fA-F]{2})");
    private static final Pattern HTML_AMP = Pattern.compile("&(?:amp|#0*38|#x0*26);", Pattern.CASE_INSENSITIVE);

    static boolean blocked(String query) {
        if (query == null || query.isEmpty()) return false;
        if (query.length() > MAX_INPUT) return true;
        String text = query.trim();
        for (int pass = 0; ; pass++) {
            Matcher url = SEARCH_URL.matcher(text);
            if (url.find()) {
                String path = url.group(2) == null ? "" : decode(decode(url.group(2)));
                Matcher media = MEDIA_PATH.matcher(path);
                return matches(url.group(1)) || matches(path) || (media.find() && matches(media.group(1)))
                        || searchFields(url.group(3), false);
            }
            if (pass == 2 || text.indexOf('%') < 0) return matches(text);
            text = decode(text);
        }
    }

    // Split before decoding. Check each actual search value independently of tracking parameters.
    private static boolean searchFields(String query, boolean contextual) {
        if (query == null) return false;
        for (String field : query.split("&")) {
            int equals = field.indexOf('=');
            if (equals < 1 || !SEARCH_FIELD.matcher(decode(field.substring(0, equals))).matches()) continue;
            String value = field.substring(equals + 1);
            if (contextual ? photoCue(value) : matches(decode(decode(value)))) return true;
        }
        return false;
    }

    static boolean photoSourceCue(String path, String query) {
        return photoCue(path) || searchFields(query, true);
    }

    static boolean photoCue(String value) {
        if (value == null || value.isEmpty()) return false;
        if (value.length() > MAX_INPUT) return true;
        String text = " " + normalize(decode(decode(value))) + " ";
        for (String term : NEUTRAL) if (text.contains(term)) return false;
        for (String term : CONTEXT) if (text.contains(term)) return true;
        return false;
    }

    private static String decode(String text) {
        if (text.indexOf('%') < 0 && text.indexOf('+') < 0) return text;
        try {
            return URLDecoder.decode(LITERAL_PERCENT.matcher(text).replaceAll("%25"), "UTF-8");
        } catch (UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static boolean matches(String query) {
        String normalized = normalize(query.indexOf('&') < 0 ? query : HTML_AMP.matcher(query).replaceAll(" "));
        if (normalized.isEmpty() || SUPPORT.contains(normalized)) return false;
        String[] tokens = words(normalized);
        if (EXACT_KEYS.contains(String.join("", tokens))) return true;
        // Match only whole tokens. Joining small adjacent tokens catches p.o.r.n and spaced
        // letters without matching innocent substrings. No unbounded regular expressions.
        StringBuilder key = new StringBuilder(MAX_KEY);
        for (int start = 0; start < tokens.length; start++) {
            key.setLength(0);
            for (int end = start; end < tokens.length; end++) {
                if (tokens[end].length() > MAX_KEY - key.length()) break;
                key.append(tokens[end]);
                if (KEYS.contains(key.toString())) return true;
            }
        }
        return false;
    }

    private static String[] words(String normalized) {
        String[] tokens = normalized.split(" ");
        for (int i = 0; i < tokens.length; i++) {
            String word = tokens[i];
            if (word.length() >= 6 && word.startsWith("وال")) tokens[i] = word.substring(3);
            else if (word.length() >= 5 && word.startsWith("ال")) tokens[i] = word.substring(2);
        }
        return tokens;
    }

    private static String normalize(String input) {
        String folded = Normalizer.normalize(input, Normalizer.Form.NFKD).toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(folded.length());
        boolean space = false;
        for (int i = 0; i < folded.length();) {
            int c = folded.codePointAt(i);
            i += Character.charCount(c);
            int type = Character.getType(c);
            if (type == Character.FORMAT || c == 0x0640) continue; // bidi controls, joiners, tatweel
            boolean mark = type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
                    || type == Character.ENCLOSING_MARK;
            if (mark && (c < 0x0900 || c > 0x097f)) continue;
            if (!Character.isLetterOrDigit(c) && !mark) {
                space = out.length() != 0;
                continue;
            }
            if (space) out.append(' ');
            space = false;
            if (c == 'ى' || c == 'ی') c = 'ي';
            else if (c == 'ک') c = 'ك';
            else if (c == 'ة') c = 'ه';
            else if (Character.isDigit(c)) c = '0' + Character.digit(c, 10);
            out.appendCodePoint(c);
        }
        return out.toString();
    }
}
