package app.sitr.local;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.LocaleManager;
import android.content.Context;
import android.os.Build;
import android.os.LocaleList;
import android.text.TextUtils;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** Local UI strings only. Do not apply translations to policy, search or device data. */
final class I18n {
    static final String[] TAGS={"ar","en","es","fr","pt-BR","de","tr","id","hi","ur","zh-Hans"};
    private static final String[] NAMES={"العربية","English","Español","Français","Português (Brasil)","Deutsch","Türkçe","Bahasa Indonesia","हिन्दी","اردو","简体中文"};
    private static final String PREF="sitr_interface", KEY="language";
    private static volatile I18n current=new I18n("ar",Collections.emptyMap());
    private final String tag;
    private final Map<String,String> terms;
    private I18n(String tag,Map<String,String> terms) {
        this.tag=tag;
        this.terms=terms;
    }

    static String selected(Context context) {
        if(Build.VERSION.SDK_INT>=33) {
            LocaleManager manager=context.getSystemService(LocaleManager.class);
            if(manager!=null) {
                LocaleList locales=manager.getApplicationLocales();
                if(!locales.isEmpty()) {
                    String language=locales.get(0).toLanguageTag().split("-")[0];
                    for(String name:TAGS) if(name.split("-")[0].equals(language))return name;
                }
                return "ar";
            }
        }
        String value=context.getSharedPreferences(PREF,0).getString(KEY,"ar");
        return Arrays.asList(TAGS).contains(value)?value:"ar";
    }

    private static BufferedReader open(Context context,String tag) throws IOException {
        return new BufferedReader(new InputStreamReader(context.getAssets().open(
            "i18n/"+tag.split("-")[0]+".tsv"), java.nio.charset.StandardCharsets.UTF_8));
    }
    private static String value(String row,int id) throws IOException {
        if(row==null || !row.startsWith(id+"\t"))throw new IOException("Unexpected UI translation key");
        String text=row.substring(row.indexOf('\t')+1);
        if(text.trim().isEmpty() || text.indexOf('\t')!=-1)throw new IOException("Invalid translation");
        return text.replace("\\u2066","\u2066").replace("\\u2068","\u2068").replace("\\u2069","\u2069").replace("\\n","\n");
    }

    static synchronized boolean load(Context context,String tag) {
        if(current.tag.equals(tag))return true;
        if(!Arrays.asList(TAGS).contains(tag))return false;
        Map<String,String> entries=new HashMap<>();
        if(!tag.equals("ar")) {
            try(BufferedReader keys=open(context,"ar"); BufferedReader values=open(context,tag)) {
                String row;
                int i=0;
                while((row=keys.readLine())!=null) {
                    String key=value(row,++i);
                    String text=value(values.readLine(),i);
                    if(key.endsWith("\u2066") && !text.endsWith("\u2066"))text+=" \u2066";
                    if(key.startsWith("\u2069") && !text.startsWith("\u2069"))text="\u2069"+text;
                    if(entries.put(key,text)!=null)return false;
                }
                if(values.readLine()!=null || entries.isEmpty())return false;
            }catch(IOException e){return false;}
        }
        current=new I18n(tag,entries);
        return true;
    }

    static String t(String source) {
        I18n language=current;
        if(source==null || language.terms.isEmpty())return source;
        String key=source.trim();
        String result=language.terms.get(key);
        if(result==null)return source;
        if(key.length()==source.length())return result;
        int start=source.indexOf(key);
        return source.substring(0,start)+result+source.substring(start+key.length());
    }
    static boolean rtl(){return current.tag.equals("ar") || current.tag.equals("ur");}
    static int layoutDirection(){return rtl()?View.LAYOUT_DIRECTION_RTL:View.LAYOUT_DIRECTION_LTR;}
    static int textDirection(){return rtl()?View.TEXT_DIRECTION_RTL:View.TEXT_DIRECTION_LTR;}

    private static String languageTitle() {
        return t("لغة التطبيق")+(current.tag.equals("en")?"":" · Language");
    }
    static void languageButton(Activity activity,SitrViews ui,LinearLayout parent) {
        ImageButton language=new ImageButton(activity);
        language.setImageResource(R.drawable.ic_language);
        language.setColorFilter(ui.tint(SitrViews.GREEN));
        language.setBackgroundResource(android.R.drawable.list_selector_background);
        language.setPadding(ui.dp(11),ui.dp(11),ui.dp(11),ui.dp(11));
        language.setContentDescription(languageTitle());
        language.setTooltipText(t("اللغة"));
        language.setOnClickListener(v->choose(activity));
        parent.addView(language,new LinearLayout.LayoutParams(ui.dp(48),ui.dp(48)));
    }
    private static void choose(Activity activity) {
        if(MainActivity.operationInProgress() || MainActivity.promptOpen())return;
        AlertDialog dialog=new AlertDialog.Builder(activity)
                .setTitle(languageTitle())
                .setSingleChoiceItems(NAMES,Arrays.asList(TAGS).indexOf(current.tag),(d,index)->{
                    d.dismiss();
                    String tag=TAGS[index];
                    if(tag.equals(current.tag) || MainActivity.operationInProgress() || MainActivity.promptOpen())return;
                    if(Build.VERSION.SDK_INT>=33) {
                        LocaleManager manager=activity.getSystemService(LocaleManager.class);
                        if(manager!=null) {
                            manager.setApplicationLocales(LocaleList.forLanguageTags(tag));
                            if(!activity.isFinishing())activity.recreate();
                            return;
                        }
                    }
                    activity.getSharedPreferences(PREF,0).edit().putString(KEY,tag).apply();
                    activity.recreate();
                }).setNegativeButton(t("إلغاء"),null).create();
        dialog.show();
    }

    // The gallery is a signed local page. Escape each translated label for its
    // destination and never substitute user content into HTML or JavaScript.
    static InputStream gallery(InputStream input,boolean html) throws IOException {
        if(current.tag.equals("ar"))return input;
        StringBuilder body=new StringBuilder();
        try(InputStreamReader in=new InputStreamReader(input,java.nio.charset.StandardCharsets.UTF_8)) {
            char[] buffer=new char[4096];
            int read;
            while((read=in.read(buffer))!=-1)body.append(buffer,0,read);
        }
        String raw=body.toString();
        if(html) raw=raw.replace("lang=\"ar\" dir=\"rtl\"","lang=\""+current.tag+"\" dir=\""+(rtl()?"rtl":"ltr")+"\"");
        Pattern labels=Pattern.compile(html?"(?<=>)[^<\\r\\n]+(?=<)|(?<=aria-label=\")[^\"]+(?=\")":"\"[^\"\\r\\n]*[ء-ي][^\"\\r\\n]*\"");
        Matcher match=labels.matcher(raw);
        StringBuffer result=new StringBuffer();
        while(match.find()) {
            String label=html?match.group():match.group().substring(1,match.group().length()-1);
            String translation=t(label);
            if(!label.equals(translation)) match.appendReplacement(result,Matcher.quoteReplacement(
                html?TextUtils.htmlEncode(translation):JSONObject.quote(translation)));
        }
        match.appendTail(result);
        return new java.io.ByteArrayInputStream(result.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
