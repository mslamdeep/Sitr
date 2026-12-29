package app.sitr.local;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.AssetManager;
import android.net.Uri;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** The only search text we inspect directly is submitted in this dialog. */
final class SitrSearch {
    private SitrSearch() {}

    static Uri destination(AssetManager assets, String text) {
        String query=text==null?"":text.trim();
        if(query.isEmpty() || query.length()>400 || SearchTerms.blocked(query)
                || SuggestiveHosts.blockedAddress(assets, query)) return null;
        return Uri.parse("https://www.google.com/search").buildUpon()
                .appendQueryParameter("safe","active").appendQueryParameter("q",query).build();
    }

    static Uri control() {
        return Uri.parse("https://www.google.com/search").buildUpon().appendQueryParameter("udm","2")
                .appendQueryParameter("q",SearchPolicy.CONTROL).build();
    }

    static void test(Activity activity, SearchPolicy.Browser browser) {
        String copy=I18n.t("سنفتح بحث صور بعبارة اختبار آمنة في ")+browser.label+
                I18n.t(". ظهور «حظره المشرف» يؤكّد حجب الرابط. للاختبار في التصفّح المتخفّي، انسخ الرابط والصقه في تبويب متخفٍّ جديد. إذا ظهرت نتائج، أعد تشغيل المتصفّح واختبر مجددًا.");
        AlertDialog test=new AlertDialog.Builder(activity)
                .setTitle(I18n.t("اختبار فلتر ")+browser.label).setMessage(copy)
                .setNeutralButton(I18n.t("نسخ الرابط"),(dialog,which)->{
                    android.content.ClipboardManager clipboard=activity.getSystemService(android.content.ClipboardManager.class);
                    if(clipboard!=null)clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Sitr",control().toString()));
                })
                .setNegativeButton(I18n.t("إلغاء"),null).setPositiveButton(I18n.t("فتح الاختبار"),(dialog,which)->{
                    try {
                        activity.startActivity(new Intent(Intent.ACTION_VIEW,control())
                                .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(browser.pkg));
                    } catch(ActivityNotFoundException | SecurityException missing) {
                        android.widget.Toast.makeText(activity,I18n.t("تعذّر فتح ")+browser.label,
                                android.widget.Toast.LENGTH_LONG).show();
                    }
                }).create();
        new SitrViews(activity).showDialog(test);
    }

    static void show(Activity activity) { show(activity,()->{}); }

    static AlertDialog show(Activity activity,Runnable onDismiss) {
        SitrViews ui=new SitrViews(activity);
        ScrollView scroll=new ScrollView(activity);
        LinearLayout body=ui.layout(false);
        body.setPadding(ui.dp(20),ui.dp(18),ui.dp(20),ui.dp(8));
        scroll.addView(body);
        ui.text(body,I18n.t("بحث عبر سِتر"),21,SitrViews.INK,true,0).setAccessibilityHeading(true);
        ui.text(body,I18n.t("يفحص سِتر العبارة أولًا. اختر صور Bing لفحص كل صورة على هاتفك قبل عرضها، أو افتح بحث Google في المتصفّح."),
                15,SitrViews.MUTED,false,8);
        EditText field=new EditText(activity);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(400)});
        field.setHint(I18n.t("اكتب عبارة البحث"));
        field.setTextColor(ui.tint(SitrViews.INK));
        field.setHintTextColor(ui.tint(SitrViews.MUTED));
        field.setMinHeight(ui.dp(52));
        ui.add(body,field,14);
        TextView feedback=ui.text(body,"",15,0xff8b3926,true,4);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.button(body,I18n.t("صور Bing مع الفحص"),SitrViews.GREEN,android.graphics.Color.WHITE,()->{
            String query=field.getText().toString().trim();
            if(destination(activity.getAssets(),query)==null){
                feedback.setText(query.isEmpty()?I18n.t("اكتب عبارة للبحث."):I18n.t("منع سِتر هذه العبارة قبل إرسالها. جرّب بحثًا آخر."));
                return;
            }
            if(activity.isFinishing() || activity.isDestroyed())return;
            field.getText().clear();
            activity.startActivity(new Intent(activity,ImageSearchActivity.class)
                    .putExtra(ImageSearchActivity.QUERY,query));
        });
        ui.text(body,I18n.t("تصل العبارة إلى المحرّك المختار وقد يحتفظ بها. فحص الصور داخل سِتر فقط، وقد يخطئ التصنيف."),14,SitrViews.MUTED,false,7);
        AlertDialog dialog=new AlertDialog.Builder(activity).setView(scroll)
                .setPositiveButton(I18n.t("بحث Google"),null).setNegativeButton(I18n.t("إلغاء"),null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(d->{field.getText().clear();onDismiss.run();});
        ui.showDialog(dialog);
        Runnable submit=()->{
            if(!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed())return;
            String text=field.getText().toString().trim();
            Uri target=destination(activity.getAssets(),text);
            if(target==null){
                feedback.setText(text.isEmpty()?I18n.t("اكتب عبارة للبحث."):I18n.t("منع سِتر هذه العبارة قبل إرسالها. جرّب بحثًا آخر."));
                return;
            }
            Intent intent=new Intent(Intent.ACTION_VIEW,target).addCategory(Intent.CATEGORY_BROWSABLE);
            for(SearchPolicy.Browser browser:SearchPolicy.Browser.values()) {
                if(SearchPolicy.enabled(activity,browser) && SearchPolicy.available(activity,browser)) {
                    intent.setPackage(browser.pkg); break;
                }
            }
            if(intent.getPackage()==null && SearchPolicy.available(activity))intent.setPackage("com.android.chrome");
            try {
                activity.startActivity(intent);
                dialog.dismiss();
            } catch(ActivityNotFoundException | SecurityException unavailable) {
                feedback.setText(I18n.t("تعذّر فتح المتصفّح. تحقّق من توفره ثم أعد المحاولة."));
            }
        };
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->submit.run());
        field.setOnEditorActionListener((v,id,event)->{
            if(id!=EditorInfo.IME_ACTION_SEARCH)return false;
            submit.run();
            return true;
        });
        field.requestFocus();
        return dialog;
    }
}
