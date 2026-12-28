package app.sitr.local;

import android.content.Context;
import android.content.res.Configuration;
import android.os.LocaleList;
import android.view.View;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,36})
public class LocalizationTest {
    private static String gallery(Context app, String file) throws Exception {
        try (InputStream data=I18n.gallery(app.getAssets().open("vision/"+file),file.endsWith(".html"))) {
            return new String(data.readAllBytes(),StandardCharsets.UTF_8);
        }
    }

    @Test public void catalogsMatchAndroidLabelsAndLocalGallery() throws Exception {
        Context app=RuntimeEnvironment.getApplication();
        assertEquals(11,I18n.TAGS.length);
        try {
            for(String tag:I18n.TAGS) {
                assertTrue(tag,I18n.load(app,tag));
                boolean rtl=tag.equals("ar") || tag.equals("ur");
                Configuration config=new Configuration();
                config.setLocales(LocaleList.forLanguageTags(tag));
                Context localized=app.createConfigurationContext(config);
                assertEquals(tag,rtl?View.LAYOUT_DIRECTION_RTL:View.LAYOUT_DIRECTION_LTR,I18n.layoutDirection());
                assertEquals(tag,localized.getString(R.string.guide_welcome),I18n.t("أهلًا بك في سِتر"));
                assertTrue(tag,localized.getString(R.string.guide_step,"27").contains("27"));
                assertEquals("app.sitr.local",I18n.t("app.sitr.local"));
                String html=gallery(app,"gallery.html"), js=gallery(app,"gallery.js");
                assertTrue(tag,html.contains("lang=\""+tag+"\" dir=\""+(rtl?"rtl":"ltr")+"\""));
                assertTrue(tag,html.contains(I18n.t("فحص الصور على الهاتف")));
                assertTrue(tag,js.contains(I18n.t("حجبها سِتر")));
                if(!tag.equals("ar")) {
                    assertFalse(tag,html.contains("نتائج الصور"));
                    assertFalse(tag,js.contains("حجبها سِتر"));
                }
            }
            assertFalse(I18n.load(app,"invalid"));
        } finally { I18n.load(app,"ar"); }
    }
}
