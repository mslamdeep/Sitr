package app.sitr.local;

import org.junit.Test;

import java.util.HashSet;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertEquals;

public final class SearchTermsTest {
    @Test public void suggestivePhotoPhrasesAndMixedSiteCuesHaveDifferentScope() {
        for (String query : new String[]{"جلسات تصوير جنسية", "جلسة تصوير إيحائية", "نساء بلباس داخلي",
                "صور نساء بالملابس الداخلية", "عارضات بملابس داخلية", "hot girls", "Hot Girls Photos",
                "Sexy hot girls Photos - Download Free", "lingerie photo shoot", "women in lingerie",
                "boudoir photography", "https://google.com/search?udm=2&q=lingerie%2520photoshoot",
                "צילומי בודואר", "photos en lingerie"}) assertTrue(query, SearchTerms.blocked(query));
        for (String text : new String[]{"collection of lace underwear", "مجموعة ملابس داخلية", "bikini collection"}) {
            assertTrue(text, SearchTerms.photoCue(text));
            assertFalse(text, SearchTerms.blocked(text));
        }
        for (String text : new String[]{"underwear size chart", "lingerie sewing pattern", "hot chocolate",
                "hot model railway", "جدول المقاسات للملابس الداخلية", "جلسة تصوير عائلية", "علاج إدمان الإباحية"}) {
            assertFalse(text, SearchTerms.photoCue(text));
            assertFalse(text, SearchTerms.blocked(text));
        }
    }

    @Test public void exportedTermsAreUniqueLiteralAndRecognized() {
        List<String> terms = SearchTerms.phrases();
        assertTrue(terms.contains("porno"));
        assertTrue(terms.contains("إباحي"));
        assertEquals(terms.size(), new HashSet<>(terms).size());
        for (String term : terms) {
            assertFalse(term.trim().isEmpty());
            assertEquals(term.trim(), term);
            assertFalse(term.matches(".*[?@&*=%/#].*"));
            assertTrue(term, SearchTerms.blocked(term));
        }
    }

    @Test(expected=UnsupportedOperationException.class)
    public void policyBuilderCannotChangeTheDictionary() {
        SearchTerms.phrases().clear();
    }

    @Test public void ambiguousTermsAreExactOnly() {
        for (String term : SearchTerms.exactOnly()) {
            assertFalse(SearchTerms.phrases().contains(term));
            assertTrue(term, SearchTerms.blocked(term));
        }
        assertTrue(SearchTerms.blocked("s. e. x."));
        assertTrue(SearchTerms.blocked("N U D E"));
        assertFalse(SearchTerms.blocked("nude lipstick"));
        assertFalse(SearchTerms.blocked("the naked eye"));
        assertTrue(SearchTerms.blocked("الــعُراة"));
        assertTrue(SearchTerms.blocked("عراه"));
        assertFalse(SearchTerms.blocked("معنى كلمة عراة في اللغة العربية"));
        assertFalse(SearchTerms.blocked("sexo biológico"));
    }

    @Test public void hotIsBlockedAsAStandaloneQueryIncludingPastedSearchLinks() {
        for (String query : new String[] {
                "hot", "Hot", "HOT", "  h o t  ", "H.O.T", "h\u200Bot",
                "https://www.google.com/search?udm=2&q=hot",
                "https://www.bing.com/images/search?q=Hot&adlt=strict",
                "https://google.com/search?q=%48%4f%54", "https://google.com/search?q=h+o+t",
                "صور بنات هوت", "موديلز هوت", "صور بكيني"
        }) assertTrue(query, SearchTerms.blocked(query));
        for (String query : new String[] {
                "HOT - YouTube", "HOT – ויקיפדיה", "hot chocolate", "hot springs",
                "hot air balloon", "hot weather", "hot model railway", "flower images",
                "https://www.google.com/search?q=hot+model+railway&udm=2",
                "https://www.bing.com/images/search?source=hot&q=flower+images"
        }) assertFalse(query, SearchTerms.blocked(query));
    }

    @Test public void filtersTheDecodedQueryInMultipleLanguages() {
        for (String query : new String[] {
                "صور بنات مثيره", "الصور المثيرة", "مشاهد ساخنة من فيلم", "فيديوهات جنسيه",
                "مشاهدة افلام اباحية", "البورنو", "مقاطع عري جديدة", "رقص مغري",
                "صور خليعة", "إِبَاحِيَّات", "سكسية", "أفلام للكبار",
                "PORNO", "watch sex videos online", "explicit nude pictures", "sexy", "XXX",
                "סֶרְטֵי סֶקְס", "תמונות עירום", "فیلم سکسی", "فحش تصاویر",
                "VÍDEOS DE SEXO", "femmes nues", "порно", "СЕКС ВИДЕО"
        }) assertTrue(query, SearchTerms.blocked(query));
    }

    @Test public void catchesFormattingAndCommonAlternateSpellings() {
        for (String query : new String[] {
                "سِــــكْس", "س • ك • س", "س\u200Dك\u200Cس", "أَفْلامٌ إِبَاحِيَّة",
                "صُوَر_مُغْرِيه", "  أفلام\t\nجريئة  ", "سكسی", "سکسي", "P.0.R.N",
                "p۰rn", "p٠rn", "p-o-r-n-o", "p/o/r/n", "photos: p o r n",
                "ＰＯＲＮ", "p\u202Eorn", "p\u200Born", "X_Videos", "x n x x", "Porn+Hub"
        }) assertTrue(query, SearchTerms.blocked(query));
    }

    @Test public void decodesPastedTermsAndSearchLinksLocally() {
        for (String query : new String[] {
                "%70orno", "%2570orno", "POrNo", "free porno+pics", "100%+%70orno",
                "p%E2%80%8BOr%E2%81%A0No", "p\u200F\u2066o\uFEFFr\u200Cn\u2069o",
                "%D8%B3%D9%83%D8%B3", "https://www.google.com/search?udm=2&q=%70orno",
                "https://google.co.il/search?hl=he&q=%2573ex&source=images",
                "https://images.google.com/search?q=biology&q=xxx",
                "https://www.google.com/search?%71=%6eude#images",
                "https%3A%2F%2Fgoogle.com%2Fsearch%3Fq%3Dsexy",
                "https://www.bing.com/images/search?q=nsfw",
                "https://google.com/search?q=how+to+block+porn%26free+porno"
        }) assertTrue(query, SearchTerms.blocked(query));
        for (String term : SearchTerms.exactOnly())
            assertTrue(term, SearchTerms.blocked("https://google.com/search?q=" + term + "&udm=2"));
    }

    @Test public void decodedSupportAndHealthQueriesRemainAvailable() {
        for (String query : new String[] {
                "100% natural", "discount %zz", "sex%20education", "biological+%73ex",
                "how+to+block+%70orn", "https://google.com/search?q=porn+addiction+help&hl=en",
                "https://www.google.com/search?source=porno&q=sex%20education",
                "https://google.com.sa/search?q=علاج+إدمان+الإباحية&udm=2",
                "https://www.google.com/search?q=the+naked+eye"
        }) assertFalse(query, SearchTerms.blocked(query));
        assertTrue(SearchTerms.blocked("%25".repeat(1500)));
    }

    @Test public void ordinarySearchesMedicalTopicsAndNamesRemainAvailable() {
        assertFalse(SearchTerms.blocked(null));
        for (String query : new String[] {
                "", " \t\n", "...", "التثقيف الجنسي", "تحديد جنس الجنين", "جنسية عربية",
                "أعراض مرض السكري", "مسلسل تلفزيوني", "صور طبيعة", "صور جميلة",
                "معنى كلمة مثير", "العاب ذكاء للكبار", "صور ملابس شتوية", "المسك الأسود",
                "Nick", "Middlesex", "Essex videos", "Sussex pictures", "sex education",
                "biological sex", "adult education", "hot springs", "hot air balloon",
                "compornament", "Oxford English Dictionary", "חינוך מיני", "جنسیت جنین"
        }) assertFalse(query, SearchTerms.blocked(query));
    }

    @Test public void helpPhrasesDoNotCreateBlanketExceptions() {
        assertFalse(SearchTerms.blocked("عِلاج إدمان الإباحية"));
        assertFalse(SearchTerms.blocked("HOW TO BLOCK PORN?"));
        assertFalse(SearchTerms.blocked("גמילה מפורנו"));
        assertTrue(SearchTerms.blocked("علاج إدمان الإباحية صور عارية"));
        assertTrue(SearchTerms.blocked("how to block porn free porn"));
    }
}
