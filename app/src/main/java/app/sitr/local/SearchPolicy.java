package app.sitr.local;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Looper;

import org.json.JSONArray;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Each browser has its own opt-in, independent restrictions and release journal. */
final class SearchPolicy {
    enum Browser {
        CHROME("Chrome","com.android.chrome"),
        BRAVE("Brave","com.brave.browser"),
        EDGE("Edge","com.microsoft.emmx");
        final String label,pkg;
        Browser(String label,String pkg) { this.label=label; this.pkg=pkg; }
    }
    static final String CONTROL="sitr-word-check-731";
    private static final String FORMAT="rules_format";
    private static final int FORMAT_CURRENT=4;
    private static final String NEXT="pending_update";
    private static final String BLOCK = "URLBlocklist";
    private static final String SAFE = "ForceGoogleSafeSearch";
    private static final String RULES = "published_rules";
    private static final String ADDED_SAFE = "added_safe_search";
    private static final String ACTIVE = "confirmed";
    private static final int LIMIT = 1000;
    private static final String[] SEARCH = {"google.com?q=", "bing.com?q=", "google.co.il?q="};

    private SearchPolicy() {}

    private static SharedPreferences journal(Context c, Browser browser) {
        // 0.7.0 used the unsuffixed journal exclusively for stable Chrome.
        return c.getSharedPreferences("sitr_search_policy"+
                (browser==Browser.CHROME ? "" : "_"+browser.pkg), Context.MODE_PRIVATE);
    }

    // A local record of Android's last acknowledgement, not a live test of Chrome.
    static boolean enabled(Context c) {
        for(Browser browser: Browser.values())if(enabled(c,browser))return true;
        return false;
    }

    static boolean enabled(Context c,Browser browser) {
        return journal(c,browser).getBoolean(ACTIVE,false);
    }

    static boolean recorded(Context c,Browser browser) {
        return journal(c,browser).contains(RULES);
    }

    static boolean needsUpdate(Context c,Browser browser) {
        SharedPreferences state=journal(c,browser);
        return state.contains(RULES) && (!state.getBoolean(ACTIVE,false) ||
                state.getInt(FORMAT,0)!=FORMAT_CURRENT || state.contains(NEXT) ||
                !currentRules().equals(state.getString(RULES,null)));
    }

    static boolean available(Context c) {
        return available(c,Browser.CHROME);
    }

    @SuppressWarnings("deprecation")
    static boolean available(Context c,Browser browser) {
        try {
            return c.getPackageManager().getApplicationInfo(browser.pkg, 0).enabled;
        } catch (PackageManager.NameNotFoundException | SecurityException absent) {
            return false;
        }
    }

    // Chrome compares query tokens literally, including case and percent escapes.
    // Match the entire q value. A trailing * would also block unrelated longer words.
    // See https://support.google.com/chrome/a/answer/9942583
    private static String encode(String word) {
        try {
            return URLEncoder.encode(word, "UTF-8").replace("*", "%2A");
        } catch (UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static String patterns(List<String> phrases) {
        return patterns(phrases, false);
    }

    private static String patterns(List<String> phrases, boolean includePhotoRules) {
        Set<String> values = new LinkedHashSet<>();
        for (String word : phrases) {
            if (word == null || word.trim().isEmpty()) continue;
            values.add(encode(word.trim()));
        }
        if (values.isEmpty() || values.size() > (LIMIT-1) / SEARCH.length)
            throw new IllegalStateException(I18n.t("تعذّر إعداد قائمة البحث ضمن حدود المتصفّح."));
        Set<String> rules = new LinkedHashSet<>();
        for (String value : values) {
            for (String search : SEARCH) rules.add(search + value);
        }
        // Local matching folds case. Chrome does not, so cover common variants
        // of short direct queries before using spare slots for encoded spaces.
        if(values.contains("porno"))rules.add(SEARCH[0]+CONTROL);
        for (String variant : new String[]{"HOT","Hot","PORN","Porn","PORNO","Porno","SEX"}) {
            if (!values.contains(variant.toLowerCase(java.util.Locale.ROOT))) continue;
            for (String search : SEARCH) {
                if (rules.size() == LIMIT) break;
                rules.add(search + variant);
            }
        }
        for (String variant : new String[]{"XXX","SEXY","Sexy"})
            if (rules.size() < LIMIT && values.contains(variant.toLowerCase(java.util.Locale.ROOT)))
                rules.add(SEARCH[0] + variant);
        if (includePhotoRules) {
            // Keep mixed-use sites available outside these photo searches.
            for (String term : new String[]{"hot girl","Hot Girls","HOT GIRLS","hot girls photos",
                    "lingerie photoshoot","women in lingerie","نساء بملابس داخلية","جلسات تصوير مثيرة","بنات بلباس داخلي"})
                rules.add(SEARCH[0] + encode(term));
            rules.add(SEARCH[0] + "hot%20girls");
            rules.add("unsplash.com/s/photos/hot-girl");
            rules.add("pexels.com/search/hot%20girl");
            if (rules.size() > LIMIT)
                throw new IllegalStateException(I18n.t("تعذّر إعداد قائمة البحث ضمن حدود المتصفّح."));
        }
        for (String value : values) {
            if (rules.size() == LIMIT) break;
            if (!value.contains("+")) continue;
            for (String search : SEARCH) {
                if (rules.size() == LIMIT) break;
                rules.add(search + value.replace("+", "%20"));
            }
        }
        // Publish in the JSON string format documented for managed Chrome on Android.
        return new JSONArray(rules).toString();
    }

    private static DevicePolicyManager owner(Context c) {
        if (Looper.myLooper() == Looper.getMainLooper())
            throw new IllegalStateException(I18n.t("تعذّر تنفيذ طلب المتصفّح في الخلفية."));
        try {
            if (Enrollment.verifiedOwner(c)) return c.getSystemService(DevicePolicyManager.class);
        } catch (RuntimeException unavailable) {
            throw new IllegalStateException(I18n.t("تعذّر التحقّق من إدارة سِتر للجهاز."), unavailable);
        }
        throw new IllegalStateException(I18n.t("يتطلّب ضبط البحث أن يكون سِتر مالكًا موثوقًا للجهاز."));
    }

    private static void save(SharedPreferences.Editor edit) {
        if (!edit.commit()) throw new IllegalStateException(I18n.t("تعذّر حفظ حالة فلتر البحث. أعد المحاولة."));
    }

    private static boolean matches(Bundle b, String rules, boolean safe) {
        return rules.equals(b.getString(BLOCK)) && (!safe || b.getBoolean(SAFE));
    }

    private static Bundle read(DevicePolicyManager dpm, ComponentName admin,Browser browser) {
        try {
            Bundle result=dpm.getApplicationRestrictions(admin,browser.pkg);
            if(result==null)throw new IllegalStateException();
            return result;
        } catch (RuntimeException failure) {
            throw new IllegalStateException(I18n.t("تعذّرت قراءة إعدادات ")+browser.label+I18n.t(". أعد المحاولة."), failure);
        }
    }

    private static void write(DevicePolicyManager dpm, ComponentName admin,Browser browser,Bundle changes) {
        try {
            dpm.setApplicationRestrictions(admin,browser.pkg,changes);
        } catch (RuntimeException failure) {
            throw new IllegalStateException(I18n.t("تعذّر حفظ إعدادات ")+browser.label+I18n.t(". راجع إدارة الجهاز."), failure);
        }
    }

    static void enable(Context c) { enable(c,Browser.CHROME); }

    private static boolean managed(Bundle b,SharedPreferences state) {
        String block=b.getString(BLOCK);
        return block!=null && (block.equals(state.getString(RULES,null)) || block.equals(state.getString(NEXT,null)));
    }

    // The APK's rules are immutable. Compare the actual payload even if an edit
    // kept the same policy format and the same number of entries.
    private static final class Bundled {
        static final String RULES=buildRules();
    }

    private static String currentRules() { return Bundled.RULES; }

    private static String buildRules() {
        List<String> terms=new ArrayList<>(SearchTerms.phrases());
        terms.addAll(SearchTerms.exactOnly());
        terms.add(SearchTerms.HOT_QUERY);
        return patterns(terms, true);
    }

    enum Status { OFF, MISSING, UPDATE, CURRENT, CONFLICT, UNKNOWN }

    static synchronized EnumMap<Browser,Status> recordedStates(Context c) {
        var states=new EnumMap<Browser,Status>(Browser.class);
        for(Browser browser:Browser.values()) {
            if(!recorded(c,browser))continue;
            states.put(browser,available(c,browser)?inspect(c,browser):Status.MISSING);
        }
        return states;
    }

    static String summary(Context c) {
        var states=recordedStates(c);
        // A removed browser must not hide an actionable update for another one.
        if(states.containsValue(Status.UPDATE))return "update";
        for(Status status:states.values())
            if(status!=Status.CURRENT)return status.name().toLowerCase(java.util.Locale.ROOT);
        return states.isEmpty()?"off":"current";
    }

    // Read Android's copy, including all entries. A saved preference alone cannot
    // establish that another app still has the restrictions we published.
    static synchronized Status inspect(Context c,Browser browser) {
        try {
            SharedPreferences state=journal(c,browser);
            Bundle live=read(owner(c),new ComponentName(c,AdminReceiver.class),browser);
            if(live.containsKey("URLBlacklist") || (live.containsKey(BLOCK) && !managed(live,state)))
                return Status.CONFLICT;
            if(!state.contains(RULES))return Status.OFF;
            if(!live.containsKey(BLOCK))return Status.MISSING;
            if(needsUpdate(c,browser) || !matches(live,currentRules(),state.getBoolean(ADDED_SAFE,false)))
                return Status.UPDATE;
            return Status.CURRENT;
        } catch(RuntimeException unavailable) {
            return Status.UNKNOWN;
        }
    }

    static void enable(Context c,Browser browser) { enable(c,browser,false); }

    static synchronized void enable(Context c,Browser browser,boolean republish) {
        if(!available(c,browser))throw new IllegalStateException(I18n.t("ثبّت ")+browser.label+I18n.t(" وفعّله أولًا."));
        DevicePolicyManager dpm=owner(c);
        ComponentName admin=new ComponentName(c,AdminReceiver.class);
        SharedPreferences state=journal(c,browser);
        String rules=currentRules();
        Bundle before=read(dpm,admin,browser);
        String previous=state.getString(RULES,null);
        boolean updating=previous!=null;
        if(before.containsKey("URLBlacklist") || (before.containsKey(BLOCK) && !managed(before,state)))
            throw new IllegalStateException(I18n.t("توجد سياسة حجب أخرى في ")+browser.label+I18n.t(". تركها سِتر كما هي."));
        boolean addSafe=!before.containsKey(SAFE) ||
                (state.getBoolean(ADDED_SAFE,false) && before.getBoolean(SAFE));
        if(!republish && updating && matches(before,rules,addSafe) && enabled(c,browser) && !needsUpdate(c,browser))return;
        // Both exact values are releasable even if Android kills the process during an upgrade.
        SharedPreferences.Editor stage=state.edit();
        if(updating)stage.putString(NEXT,rules);
        else stage.putString(RULES,rules).putBoolean(ACTIVE,false);
        save(stage.putBoolean(ADDED_SAFE,addSafe));
        boolean attempted=false;
        try {
            Bundle current=read(dpm,admin,browser);
            if(current.containsKey("URLBlacklist") ||
                current.containsKey(BLOCK)!=before.containsKey(BLOCK) ||
                (current.containsKey(BLOCK) && (!managed(current,state) ||
                    !java.util.Objects.equals(current.getString(BLOCK),before.getString(BLOCK)))) ||
                !java.util.Objects.equals(current.get(SAFE),before.get(SAFE)))
                throw new IllegalStateException(I18n.t("تغيّرت سياسة المتصفّح. أعد الفحص."));
            Bundle changed=new Bundle(current);
            changed.putString(BLOCK,rules);
            if(addSafe)changed.putBoolean(SAFE,true);
            attempted=true;
            write(dpm,admin,browser,changed);
            if(!matches(read(dpm,admin,browser),rules,addSafe))
                throw new IllegalStateException(I18n.t("لم يؤكّد أندرويد حفظ قواعد البحث في ")+browser.label+".");
            save(state.edit().putString(RULES,rules).remove(NEXT)
                    .putInt(FORMAT,FORMAT_CURRENT).putBoolean(ACTIVE,true));
        } catch(IllegalStateException failure) {
            if(!updating) {
                if(!attempted)save(state.edit().clear());
                else try { disable(c,browser); }
                catch(IllegalStateException cleanup) {
                    failure.addSuppressed(cleanup);
                    throw new IllegalStateException(I18n.t("ربما بقيت قواعد في ")+browser.label+I18n.t(". أعد الفحص برمزك."),failure);
                }
            }
            // For a failed upgrade keep the prior rules, and any staged value, available
            // for a PIN-authorized retry or removal. Never fall back to disabling the filter.
            throw failure;
        }
    }

    static synchronized void disable(Context c) {
        IllegalStateException error=null;
        for(Browser browser:Browser.values()) {
            try { disable(c,browser); }
            catch(IllegalStateException problem) {
                if(error==null)error=problem;else error.addSuppressed(problem);
            }
        }
        if(error!=null)throw error;
    }

    static synchronized void disable(Context c,Browser browser) {
        SharedPreferences state=journal(c,browser);
        if(!state.contains(RULES))return;
        DevicePolicyManager dpm=owner(c);
        ComponentName admin=new ComponentName(c,AdminReceiver.class);
        Bundle current=read(dpm,admin,browser);
        boolean block=managed(current,state);
        boolean safe=(block || enabled(c,browser)) && state.getBoolean(ADDED_SAFE,false) && current.getBoolean(SAFE);
        if(block || safe) {
            Bundle changed=new Bundle(current);
            if(block)changed.remove(BLOCK);
            if(safe)changed.remove(SAFE);
            write(dpm,admin,browser,changed);
            Bundle check=read(dpm,admin,browser);
            if((block && managed(check,state)) || (safe && check.getBoolean(SAFE)))
                throw new IllegalStateException(I18n.t("لم يؤكّد أندرويد رفع فلتر ")+browser.label+I18n.t(". أعد المحاولة برمزك."));
        }
        save(state.edit().clear());
    }
}
