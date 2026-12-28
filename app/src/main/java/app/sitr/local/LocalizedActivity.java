package app.sitr.local;

import android.app.Activity;
import android.content.Context;

/** Apply the selected language to resource strings, dialogs and layout as one unit. */
abstract class LocalizedActivity extends Activity {
    private String createdFor;

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        createdFor=I18n.selected(base);
        I18n.load(base,createdFor);
        // Keep the activity's own context and services. Override only the locale,
        // leaving display, night mode and window configuration under OS control.
        android.content.res.Configuration override=new android.content.res.Configuration();
        override.setLocales(android.os.LocaleList.forLanguageTags(createdFor));
        applyOverrideConfiguration(override);
    }

    @Override protected void onStart() {
        super.onStart();
        if(!createdFor.equals(I18n.selected(this)) && !isFinishing() && !isChangingConfigurations())
            recreate();
    }
}
