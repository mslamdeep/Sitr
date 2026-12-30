package app.sitr.local;

import android.content.Context;
import android.os.Build;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

import app.sitr.local.SearchPolicy.Browser;

/** One visible approval covers only the settings and installed browsers shown at review.
 * The plan is never saved, sent over ADB or replayed on resume or update. */
final class FullProtection {
    final Policy.DnsPlan dns;
    final boolean managed, local, triple;
    private final boolean multiple;
    private final EnumSet<Browser> browsers=EnumSet.noneOf(Browser.class);

    static boolean supportsTriple(Policy.DnsPlan dns) {
        return Build.VERSION.SDK_INT>=30 && (dns.mode==Policy.DnsSetup.AUTOMATIC ||
                dns.mode==Policy.DnsSetup.SITR_HOST);
    }

    FullProtection(Context context, Policy policy) {
        dns=policy.dnsPlan();
        managed=policy.isManaged();
        local=policy.isCompatibility();
        multiple=policy.multiple();
        triple=supportsTriple(dns);
        for(Browser browser:Browser.values())
            if(SearchPolicy.available(context,browser))browsers.add(browser);
    }

    String names() {
        List<String> names=new ArrayList<>();
        for(Browser browser:browsers)names.add(browser.label);
        return String.join(" / ",names);
    }

    boolean applies(Context context,Policy policy) {
        return Enrollment.verifiedOwner(context) && !policy.hasInheritedDnsRestriction()
                && dns.matches(policy.dnsPlan()) && managed==policy.isManaged()
                && local==policy.isCompatibility() && multiple==policy.multiple()
                && (!managed || policy.isEnforced());
    }

    // Never weaken an existing lock to recover an optional feature. Each browser
    // retains its own ownership checks, readback and rollback in SearchPolicy.
    String apply(Context context, Policy policy) throws Exception {
        if(!applies(context,policy) || !new PinStore(context).readyForSetup())
            throw new IllegalStateException(I18n.t("تغيّرت حالة الحماية. أعد الفحص والطلب."));
        if(triple && !local)policy.enableCompatibility(dns,managed,false);
        else if(!managed)policy.enableDnsOnly(dns,false);
        if(!policy.isEnforced())throw new IllegalStateException(I18n.t("أكمل إعداد الحماية قبل تغيير فلتر البحث."));
        List<String> issues=new ArrayList<>();
        if(triple && !multiple) {
            try {policy.setMultiple(true);}
            catch(IllegalStateException unavailable) {issues.add(I18n.t("الفحص الثلاثي يحتاج مراجعة"));}
        }
        for(Browser browser:browsers) {
            try {
                if(SearchPolicy.available(context,browser)) {
                    var state=SearchPolicy.inspect(context,browser);
                    if(state==SearchPolicy.Status.CURRENT)continue;
                    if(state!=SearchPolicy.Status.CONFLICT && state!=SearchPolicy.Status.UNKNOWN) {
                        policy.setSearchFilter(true,browser);
                        if(SearchPolicy.inspect(context,browser)==SearchPolicy.Status.CURRENT)continue;
                    }
                }
            } catch(IllegalStateException failed) {
                // Keep checking the remaining browsers, without exposing platform errors.
            }
            issues.add(browser.label+" · "+I18n.t("راجع فلتر الكلمات"));
        }
        if(!WatchService.optIn(context))issues.add(I18n.t("لم تبدأ المراقبة. راجع إذن الإشعارات."));
        return String.join("\n",issues);
    }
}
