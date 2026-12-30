package app.sitr.local;

import static app.sitr.local.SitrViews.*;
import android.Manifest;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import app.sitr.local.SearchPolicy.Browser;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends LocalizedActivity implements RouteChecks.Listener {
    static final String REBUILD="app.sitr.local.REBUILD";
    private static final String REBUILD_LABEL="إعادة بناء الحماية";
    private static final String TOGETHER="تفعيل الحماية معًا";
    private static java.lang.ref.WeakReference<AlertDialog> confirmation=new java.lang.ref.WeakReference<>(null);
    static boolean promptOpen() {
        AlertDialog prompt=confirmation.get();
        return (prompt!=null && prompt.isShowing()) || PinDialog.showing();
    }
    private static final int ASK_NOTICE=42, SHOW_GUIDE=43, NOTICE_SETTINGS=44;
    private static final AtomicBoolean WORKING = new AtomicBoolean();
    static boolean operationInProgress() { return WORKING.get(); }
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private PinStore pin;
    private Policy policy;
    private SitrViews ui;
    private RouteChecks checks;
    private ScrollView scroll;
    private TextView badge, state, summary, network, explanation, alert, owner, dns, dnsSetting, controls, monitoring;
    private Button setup, check, passcode, primary, release, diagnosis, notify, guide, rebuild;
    private Button compatibility, multiple, wordFilter, safeSearch, connection, details;
    private Button dnsOnly, more;
    private LinearLayout browserPanel, browserRows, networkDetails;
    private boolean detailsOpen;
    private boolean missingBrowser, hasBrowser;
    private int wordCheck;
    private final java.util.EnumMap<Browser,SearchPolicy.Status> wordUpdates =
            new java.util.EnumMap<>(Browser.class);
    private TextView wifiIssue, providers, searchHint;
    private boolean visible, subscribed, awaitingManager, requestedCheck;
    private boolean rebuildRequested, recheckingUpdate, installedWithPolicy;
    private boolean approvedRebuild;
    private Policy.DnsPlan approvedDns;
    private FullProtection approvedTogether;
    private long noticeUntil;
    private long authorizedUntil;
    private final Runnable update = new Runnable() {
        @Override public void run() {
            if (!visible) return;
            refresh();
            main.postDelayed(this,3000);
        }
    };
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        pin = new PinStore(this);
        policy = new Policy(getApplicationContext());
        installedWithPolicy=policy.isManaged();
        ui = new SitrViews(this);
        checks = RouteChecks.of(this);
        awaitingManager = saved != null && saved.getBoolean("manager");
        build();
        if(saved==null)acceptRequest(getIntent());
        refresh();
        // Keep notifications, transfers and access to recovery controls uninterrupted.
        if(saved==null && Intent.ACTION_MAIN.equals(getIntent().getAction())
                && getIntent().hasCategory(Intent.CATEGORY_LAUNCHER)
                && !policy.isManaged() && !policy.hasInheritedDnsRestriction() && !Enrollment.pending(this)) {
            if (!Enrollment.verifiedOwner(this) && ActivationGuideActivity.resumeIfPending(this)) return;
            if (!WelcomeActivity.finished(this) && !Enrollment.verifiedOwner(this)) openGuide(true);
        }
    }
    private void acceptRequest(Intent intent) {
        // Only request a visible review. No extras, remote code or saved approval.
        rebuildRequested=intent!=null && REBUILD.equals(intent.getAction())
                && SetupStatus.assistantActive() && !promptOpen() && !WORKING.get();
    }
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        acceptRequest(intent);
    }
    @Override protected void onPostResume(){
        super.onPostResume();
        if(rebuildRequested){
            rebuildRequested=false;
            if (SetupStatus.assistantActive() && !awaitingManager) requestRebuild();
        }
    }
    private void openGuide(){ openGuide(false); }
    private void openGuide(boolean firstRun){
        if(!WORKING.get() && !awaitingManager)
            startActivityForResult(new Intent(this,WelcomeActivity.class)
                    .putExtra(WelcomeActivity.CONNECT, firstRun),SHOW_GUIDE);
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        // Never resume an authenticated action after activity recreation.
        out.putBoolean("manager",awaitingManager);
        super.onSaveInstanceState(out);
    }
    @Override protected void onResume(){
        super.onResume();
        visible=true;
        main.removeCallbacks(update);
        update.run();
        checkWordUpdates();
        if (awaitingManager) { awaitingManager=false; enroll(); }
    }
    @Override protected void onPause(){
        visible=false;
        wordCheck++;
        wordUpdates.clear();
        missingBrowser=false;
        main.removeCallbacks(update);
        if (subscribed) {subscribed=false; checks.unsubscribe(this);}
        super.onPause();
    }
    @Override public void changed(){ if(visible) render(); }
    private void refresh(){
        boolean need=visible && (requestedCheck || policy.hasFilter() || WatchService.requested(this));
        if (need!=subscribed){
            subscribed=need;
            if (need) checks.subscribe(this); else checks.unsubscribe(this);
        }
        render();
    }
    private ShieldMark shield;
    private TextView statusTitle, setupProgress;
    private TextView row(LinearLayout panel,String name,int icon) {
        LinearLayout line=ui.layout(true);
        line.setMinimumHeight(ui.dp(43));
        line.setPadding(0,ui.dp(4),0,ui.dp(4));
        ui.add(panel,line,0);
        TextView label=new TextView(this);
        label.setText(name);
        label.setTextColor(ui.tint(MUTED));
        label.setTextSize(14);
        label.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        label.setTextDirection(I18n.textDirection());
        label.setCompoundDrawablesRelative(ui.symbol(icon,ui.tint(GREEN),19),null,null,null);
        label.setCompoundDrawablePadding(ui.dp(8));
        line.addView(label,new LinearLayout.LayoutParams(0,-2,1.05f));
        TextView value=new TextView(this);
        value.setTextSize(14);
        value.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        value.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        value.setPadding(ui.dp(5),0,0,0);
        value.setTextDirection(I18n.textDirection());
        line.addView(value,new LinearLayout.LayoutParams(0,-2,1f));
        line.setScreenReaderFocusable(true);
        return value;
    }

    private Button menu(LinearLayout p,String text,int icon,Runnable action){
        Button b=ui.button(p,text,Color.TRANSPARENT,INK,action);
        ui.actionRow(b,icon,icon==R.drawable.ic_leave);
        return b;
    }

    private void build(){
        scroll=new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setLayoutDirection(I18n.layoutDirection());
        scroll.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),
                    i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());return i;
        });
        LinearLayout body=ui.layout(false);
        body.setGravity(Gravity.TOP|Gravity.START);
        int side=Math.max(ui.dp(16),(getResources().getDisplayMetrics().widthPixels-ui.dp(550))/2);
        body.setPadding(side,ui.dp(13),side,ui.dp(28));
        scroll.addView(body);
        LinearLayout top=ui.layout(true);
        ui.add(body,top,0);
        ui.brand(top, 39);
        badge=new TextView(this);
        badge.setBackground(ui.shape(ui.fill(FAINT),30));
        badge.setTextColor(ui.tint(GREEN));
        badge.setPadding(ui.dp(12),ui.dp(5),ui.dp(12),ui.dp(5));
        badge.setTextSize(13);
        badge.setMaxWidth((getResources().getDisplayMetrics().widthPixels-2*side)/2);
        top.addView(badge);
        I18n.languageButton(this,ui,top);

        LinearLayout hero=ui.card(body,INK);
        android.graphics.drawable.GradientDrawable backdrop=ui.shape(INK,23);
        backdrop.setOrientation(android.graphics.drawable.GradientDrawable.Orientation.TR_BL);
        backdrop.setColors(new int[]{0xff0a302c,0xff10483e,0xff146454});
        hero.setBackground(backdrop);
        LinearLayout lead=ui.layout(true);
        ui.add(hero,lead,0);
        LinearLayout copy=ui.layout(false);
        lead.addView(copy,new LinearLayout.LayoutParams(0,-2,1f));
        network=ui.text(copy,"",13,MINT,true,0);
        state=ui.text(copy,"",22,Color.WHITE,true,4);
        state.setAccessibilityHeading(true);
        state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        shield=new ShieldMark(this);
        int mark=getResources().getConfiguration().screenWidthDp>=376?74:56;
        if (getResources().getConfiguration().fontScale>1.25f) mark=46;
        LinearLayout.LayoutParams markSize=new LinearLayout.LayoutParams(ui.dp(mark),ui.dp(mark));
        markSize.setMarginStart(ui.dp(6));
        lead.addView(shield,markSize);
        summary=ui.text(hero,"",15,0xffe2f6ed,false,5);
        explanation=ui.text(hero,"",14,SAND,false,6);
        setupProgress=ui.text(hero,"",13,MINT,true,9);
        primary=ui.button(hero,"",MINT,INK,this::performNextStep);
        alert=ui.text(body,"",15,0xff854320,true,10);
        alert.setBackground(ui.shape(ui.night?0xff392c23:0xfffff1df,14));
        alert.setPadding(ui.dp(15),ui.dp(10),ui.dp(15),ui.dp(10));
        alert.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        alert.setVisibility(View.GONE);
        wifiIssue=ui.text(body,"",15,INK,true,10);
        wifiIssue.setBackground(ui.shape(ui.fill(FAINT),14));
        wifiIssue.setPadding(ui.dp(15),ui.dp(12),ui.dp(15),ui.dp(12));
        wifiIssue.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        wifiIssue.setVisibility(View.GONE);

        browserPanel=ui.card(body,SURFACE);
        safeSearch=menu(browserPanel,I18n.t("بحث عبر سِتر • فحص الصور"),R.drawable.ic_scan,this::search);
        searchHint=ui.text(browserPanel,I18n.t("يفحص سِتر الصور داخل المعرض فقط. قد يخطئ الفحص."),14,MUTED,false,2);
        ui.divider(browserPanel,12);
        ui.text(browserPanel,I18n.t("فلتر كلمات البحث"),17,INK,true,12).setAccessibilityHeading(true);
        browserRows=ui.layout(false);
        ui.add(browserPanel,browserRows,0);
        wordFilter=ui.button(browserPanel,I18n.t("فلتر كلمات البحث"),FAINT,GREEN,this::openWordSettings);

        LinearLayout status=ui.card(body,SURFACE);
        status.setPadding(ui.dp(16),ui.dp(13),ui.dp(16),ui.dp(6));
        statusTitle=ui.text(status,I18n.t("تفاصيل الحماية"),17,INK,true,0);
        statusTitle.setAccessibilityHeading(true);
        details=menu(status,I18n.t("تفاصيل الحماية"),R.drawable.ic_info,()->{
            detailsOpen=!detailsOpen;
            render();
        });
        networkDetails=ui.layout(false);
        ui.add(status,networkDetails,0);
        status=networkDetails;
        ui.divider(status,10);
        owner=row(status,I18n.t("إدارة الجهاز"),R.drawable.ic_device);
        dns=row(status,I18n.t("فلترة المواقع"),R.drawable.ic_globe);
        dnsSetting=row(status,I18n.t("إعدادات DNS"),R.drawable.ic_lock);
        controls=row(status,I18n.t("حماية التطبيق"),R.drawable.ic_shield);
        monitoring=row(status,I18n.t("فحص الشبكة"),R.drawable.ic_pulse);
        providers=ui.text(status,"",14,MUTED,false,6);
        providers.setVisibility(View.GONE);

        LinearLayout actions=ui.card(body,SURFACE);
        actions.setPadding(ui.dp(15),ui.dp(5),ui.dp(15),ui.dp(5));
        check=menu(actions,I18n.t("فحص الحماية"),R.drawable.ic_refresh,this::checkRoute);
        LinearLayout shortcuts=actions;
        LinearLayout advanced=ui.layout(false);
        more=menu(actions,I18n.t("إعدادات متقدّمة"),R.drawable.ic_tune,()->{
            boolean open=advanced.getVisibility()!=View.VISIBLE;
            advanced.setVisibility(open?View.VISIBLE:View.GONE);
            more.setText(open?I18n.t("إغلاق"):I18n.t("إعدادات متقدّمة"));
        });
        ui.add(actions,advanced,0);
        advanced.setVisibility(View.GONE);
        actions=advanced;
        dnsOnly=menu(actions,"",R.drawable.ic_globe,this::startSetup);
        multiple=menu(actions,I18n.t("الفحص الثلاثي"),R.drawable.ic_shield,this::requestMultiple);
        compatibility=menu(actions,I18n.t("الاتصال الاحتياطي"),R.drawable.ic_wireless,this::requestCompatibility);
        rebuild=menu(actions,I18n.t(REBUILD_LABEL),R.drawable.ic_tune,this::requestRebuild);
        setup=menu(actions,I18n.t("مراجعة إدارة الجهاز"),R.drawable.ic_tune,this::enroll);
        passcode=menu(shortcuts,"",R.drawable.ic_key,()->{
            if (!pin.exists()) create(false);
            else PinDialog.show(this,PinDialog.Mode.CHANGE,()->{message(I18n.t("تم تغيير رمز الحماية."));refresh();});
        });
        diagnosis=menu(actions,I18n.t("اختبار تجاوز الحجب"),R.drawable.ic_scan,this::diagnose);
        notify=menu(actions,I18n.t("تفعيل تنبيهات الشبكة"),R.drawable.ic_alert,this::allowNotifications);
        ui.divider(actions,1);
        guide=menu(shortcuts,I18n.t("دليل البداية"),R.drawable.ic_guide,this::openGuide);
        connection=menu(actions,getString(R.string.connection_shortcut),R.drawable.ic_device,
                () -> startActivity(new Intent(this,ConnectionActivity.class).setAction(Intent.ACTION_MAIN)));
        menu(shortcuts,I18n.t("الخصوصية وحدود الحماية"),R.drawable.ic_info,this::privacy);
        release=menu(actions,I18n.t("إنهاء إدارة سِتر"),R.drawable.ic_leave,this::releaseOwner);

        String version="";
        try{version=getPackageManager().getPackageInfo(getPackageName(),0).versionName;}
        catch(PackageManager.NameNotFoundException ignored){}
        TextView footer=ui.text(body,I18n.t("سِتر  •  الإصدار ")+version,13,MUTED,false,16);
        footer.setGravity(Gravity.CENTER);
        setContentView(scroll);
    }

    private enum NextStep { ENROLL, PIN, REVIEW, ENABLE, REBUILD, TEST, TOGETHER, UPDATE_WORDS }
    private NextStep nextStep;
    private void performNextStep(){
        if(WORKING.get())return;
        switch(nextStep){
            case TOGETHER: requestTogether();break;
            case UPDATE_WORDS: updateSavedWords();break;
            case REVIEW:
            case ENROLL: enroll();break;
            case PIN: if(!pin.exists())startSetup(); break;
            case ENABLE: if(!policy.isManaged())togglePolicy();break;
            case REBUILD: requestRebuild();break;
            case TEST: checkRoute();break;
        }
    }

    private void next(NextStep step,String label,boolean enabled) {
        if(nextStep!=step){
            nextStep=step;
            primary.setCompoundDrawablesRelative(null,null,null,null);
            if(step==NextStep.TEST)primary.setCompoundDrawablesRelative(
                    ui.symbol(R.drawable.ic_refresh,INK,19),null,null,null);
        }
        primary.setText(label);
        primary.setEnabled(enabled);
        primary.setAlpha(enabled?1f:.75f);
    }
    private void privacy(){
        guidance(I18n.t("الخصوصية وحدود الحماية"),new String[][]{
            {getString(R.string.family_title),getString(R.string.family_features)+" "+getString(R.string.family_search)},
            {I18n.t("كيف يعمل الحجب؟"),I18n.t("في الوضع العادي يرسل أندرويد أسماء المواقع مشفّرة إلى CleanBrowsing عبر DNS الخاص. لا يحفظ سِتر سجلّ التصفّح.")},
            {I18n.t("الاتصال الاحتياطي"),I18n.t("عند تفعيله تمرّ اتصالات التطبيقات عبر VPN محلي. تُرسل أسئلة DNS مشفّرة إلى فلتر العائلة على 853 أو عبر HTTPS على 443. لا يُرسل سِتر محتوى اتصالك إلى خادم VPN. قد يستخدم أندرويد بيانات الهاتف إذا تعذّر واي فاي.")},
            {I18n.t("الفحص الثلاثي الاختياري"),I18n.t("يسأل سِتر أيضًا Cloudflare Family وAdGuard Family عن أسماء النطاقات عبر HTTPS. يحتفظ بقرارات قصيرة في الذاكرة لمدة ٣٠ ثانية دون كتابة سجل تصفح. لا يقرأ نص البحث من اتصال مشفّر.")},
            {I18n.t("فلتر الكلمات الاختياري"),I18n.t("تختار المتصفّحات التي تتلقّى القواعد من بين Brave وChrome وEdge. لا يراقب سِتر الشاشة أو لوحة المفاتيح. يفحص «بحث عبر سِتر» العبارة على هاتفك أولًا.")},
            {I18n.t("فحص الصور"),I18n.t("عند اختيار صور Bing تصل العبارة المسموحة إلى Bing وقد يحتفظ بها. يقارن سِتر مصدر الصورة بقائمة نطاقات محلية، ويفحص وصفها وصورتها المصغّرة على الهاتف. قد يخطئ التصنيف، ويقتصر الفحص على صور سِتر.")},
            {I18n.t("ماذا يثبت الفحص؟"),I18n.t("نختبر حجب نطاق آمن والبحث الآمن في Google والتقييد المعتدل ليوتيوب، ونطلب ملفات صغيرة من Google وMozilla للتأكد من عمل التصفّح. لا يؤكّد الفحص الأساسي استجابة كل مزوّد إضافي أو تطبيق قواعد الكلمات. اختبر كل متصفّح من «فلتر كلمات البحث».")},
            {I18n.t("ما حدود الحجب؟"),getString(R.string.family_limits)+I18n.t(" يمكن لبعض التطبيقات استخدام DNS مستقل أو VPN لتجاوز الحجب.")},
            {I18n.t("إذا انقطع الإنترنت"),I18n.t("افتح فحص الشبكة. يفحص سِتر اتصال واي فاي حتى عند استخدام بيانات الهاتف. إذا تعذّر تأكيد الفلتر على المسارين، جرّب شبكة موثوقة.")},
            {I18n.t("كيف أوقف الحماية؟"),I18n.t("اختر «مراجعة إدارة الجهاز» ثم «رفع قيود سِتر بالرمز». لإنهاء الملكية اختر «إنهاء إدارة سِتر». لا يوجد رمز رئيسي أو استرداد عن بُعد.")}
        },getString(R.string.family_guide),ui::familyDnsGuide);
    }
    private void showValue(TextView label,String value,boolean verified){
        label.setText(value);
        label.setTextColor(verified?ui.tint(GREEN):ui.tint(MUTED));
    }
    private void render(){
        SetupStatus.Reading status=new SetupStatus.Reading(this,policy,pin,checks);
        boolean isOwner=status.owner, havePin=!"none".equals(status.pin), busy=status.busy;
        boolean active=status.dnsOnly || status.compatible, managed=status.managed, inherited=status.inherited;
        boolean dnsLock=status.dns, self=status.self;
        RouteChecks.Route route=status.route;
        NetworkProbe.Result report=status.report;
        boolean live=status.live, bypass=status.bypass, complete=status.protectedNow();
        badge.setText(isOwner ? I18n.t("مالك الجهاز") : policy.isAdmin() ? I18n.t("مسؤول عادي") : I18n.t("غير مُدار"));
        boolean legacy=status.legacy || status.oldVpn;
        boolean needsRebuild=legacy || status.repair;
        boolean previousFilter=status.trusted && managed && !dnsLock && policy.dnsPlan().isPreviousFilter();
        boolean available=status.trusted && managed && havePin && !"unknown".equals(status.pin);
        if(status.afterUpdate && complete){
            ((SitrApplication)getApplication()).reviewed(status);
            recheckingUpdate=installedWithPolicy;
        }
        boolean testing=status.checking;
        boolean mustReview=inherited || (managed && "unknown".equals(status.pin));
        boolean failed="fail".equals(status.probe);
        boolean pending="testing".equals(status.probe);
        boolean warning=bypass || mustReview || needsRebuild || failed || (active && !pending && !complete);
        String age=report==null ? "" : checks.age()<60_000 ? I18n.t("الآن") :
                checks.age()<120_000 ? I18n.t("قبل دقيقة") : checks.age()<180_000 ? I18n.t("قبل دقيقتين") :
                I18n.t("قبل ")+(checks.age()/60_000)+I18n.t(" دقائق");
        String transport=status.localTunnel ? DnsVpnService.routeLabel() :
                status.compatible ? I18n.t("اتصال سِتر المحلي") : route.label();
        network.setText(getString(R.string.route_age,transport,age.isEmpty()?"":"  •  "+age));
        boolean offerCompatibility = Build.VERSION.SDK_INT>=30 && status.trusted && !legacy
                && !inherited && (!managed || status.enforced || status.compatible);
        String issue=status.compatible || busy ? "" : checks.wifiNotice(route,offerCompatibility);
        wifiIssue.setText(issue);
        wifiIssue.setVisibility(issue.isEmpty()?View.GONE:View.VISIBLE);
        network.setTextColor(warning && !pending ? SAND:MINT);
        state.setText(bypass ? I18n.t("رصدنا مسارًا لتجاوز الحجب") : busy ? I18n.t("جارٍ التحقّق…") :
                isOwner && !status.trusted ? I18n.t("تعذّر تأكيد هوية سِتر") :
                !isOwner ? I18n.t("الحماية غير مفعّلة") :
                mustReview ? I18n.t("راجع القيود السابقة") :
                !havePin ? I18n.t("أنشئ رمز الحماية") :
                needsRebuild ? status.afterUpdate ? I18n.t("أكمل تحديث الحماية") : I18n.t("راجع حماية الجهاز") :
                !active ? I18n.t("أكمل إعداد سِتر") :
                pending ? status.afterUpdate && installedWithPolicy ? I18n.t("نفحص الحماية بعد التحديث") : I18n.t("جارٍ فحص الحماية") : complete ? I18n.t("حجب المواقع مفعّل") :
                failed ? I18n.t("كشف الفحص مشكلة") : I18n.t("الحماية غير مؤكّدة"));
        shield.show(pending?ShieldMark.State.CHECKING:complete?ShieldMark.State.VERIFIED:
                (warning||active)?ShieldMark.State.REVIEW:ShieldMark.State.SETUP);
        String why=bypass ? I18n.t("وصل طلب مشفّر إلى خادم آخر وأعاد عنوان نطاق الاختبار. قد تتجاوز بعض التطبيقات الفلتر.") :
                busy ? I18n.t("أبقِ سِتر مفتوحًا ريثما نتحقّق من الإعدادات.") :
                isOwner && !status.trusted ? I18n.t("راجع النسخة الموقّعة قبل متابعة التفعيل.") :
                !isOwner ? I18n.t("لتفعيل حجب المواقع الإباحية وقفل الإعدادات، يحتاج سِتر إلى إدارة الجهاز بالكامل. اطّلع على طرق التفعيل.") :
                !havePin ? I18n.t("ستحتاج إلى الرمز لتغيير الحماية أو إيقافها. احفظه في مكان آمن قبل المتابعة.") :
                inherited ? I18n.t("ما زال مدير الجهاز السابق يقيّد إعدادات DNS. راجع القيد قبل تشغيل سِتر.") :
                mustReview ? I18n.t("تعذّر التحقق من سجلّ الرمز. راجع إدارة الجهاز دون مسح البيانات.") :
                status.oldVpn ? I18n.t("ما زال أندرويد يختار اتصال سِتر السابق. أكّد برمزك لإزالته وتشغيل الحجب على شبكتك العادية.") :
                legacy ? I18n.t("وجدنا إعدادات محفوظة من النسخة السابقة. أكّد برمزك لضبط حجب المواقع على شبكتك العادية.") :
                previousFilter ? I18n.t("الفلتر السابق ما زال مضبوطًا. اختر «إعادة بناء الحماية» وأكّد برمزك لتشغيل الفلتر العائلي وتقييد يوتيوب.") :
                status.compatible && status.repair ? I18n.t("لم يكتمل تأكيد الاتصال الاحتياطي. أعد التحقّق برمزك أو راجع إدارة الجهاز.") :
                status.repair ? I18n.t("راجع إعدادات سِتر واستعد القيود الناقصة برمز الورقة. ستبقى إدارة الجهاز وبياناتك كما هي.") :
                !active ? I18n.t("سيضبط سِتر الفلتر العائلي ويختبر التصفّح والحجب قبل قفل إعدادات DNS.") :
                route.network==null ? I18n.t("اتصل بالواي فاي أو شغّل بيانات الهاتف ثم أعد الفحص.") :
                status.compatible && !live ? I18n.t("لم يتأكد اتصال الفلتر المحلي. قد يتوقّف التصفّح لحين وصول سِتر إلى خادم العائلة. تحقّق من الشبكة.") :
                route.vpn && !status.localTunnel ? I18n.t("يوجد اتصال VPN خارجي قد يتجاوز الفلتر. افصله ثم أعد الفحص.") :
                route.captive ? I18n.t("أكمل تسجيل الدخول إلى الشبكة ثم أعد الفحص.") :
                !live ? I18n.t("لم يؤكّد أندرويد الاتصال المشفّر. راجع نتيجة فحص واي فاي أو جرّب شبكة أخرى.") :
                !"ready".equals(status.pin) ? I18n.t("راجع رمز الحماية على الهاتف قبل الاعتماد على الحجب.") :
                !failed && status.limited ? I18n.t("تعذّر تتبّع تغييرات الشبكة. افتح سِتر من جديد وأعد فحص الحماية.") :
                report==null ? I18n.t("نفحص الحجب والبحث الآمن واتصال الإنترنت دون فتح أي محتوى محظور.") : I18n.t(report.detail);
        summary.setText(why);
        String note=!busy && complete && recheckingUpdate && Build.VERSION.SDK_INT>=30 ? I18n.t("اكتمل فحص التحديث. يمكنك إعادة بناء الحماية عند الحاجة.") :
                !busy && !bypass && !active && !legacy && report!=null ? I18n.t("نتيجة فحص الشبكة فقط\n")+I18n.t(report.detail) :
                !busy && !bypass && !active && !legacy && testing ? I18n.t("جارٍ فحص الشبكة دون تفعيل الحماية…") :
                !busy && !bypass && !active && route.network==null ? I18n.t("لا يوجد اتصال بالإنترنت.") :
                !busy && complete && Build.VERSION.SDK_INT<30 ? I18n.t("على أندرويد 10 يمنع سِتر حذفه، ولا يضمن منع الإيقاف الإجباري أو مسح البيانات.") : "";
        explanation.setText(note);
        explanation.setVisibility(note.isEmpty()?View.GONE:View.VISIBLE);

        statusTitle.setText(managed?I18n.t("تفاصيل الحماية"):I18n.t("حالة الجهاز"));
        // Only hide the technical rows after a successful check on this network.
        statusTitle.setVisibility(complete?View.GONE:View.VISIBLE);
        details.setVisibility(complete?View.VISIBLE:View.GONE);
        details.setText(detailsOpen?I18n.t("إغلاق"):I18n.t("تفاصيل الحماية"));
        networkDetails.setVisibility(!complete || detailsOpen?View.VISIBLE:View.GONE);
        showValue(owner,isOwner ? status.trusted ? I18n.t("سِتر") : I18n.t("الهوية غير مؤكّدة") :
                policy.isAdmin()?I18n.t("صلاحية محدودة"):I18n.t("لم تُفعّل"),status.trusted);
        showValue(dns,bypass ? I18n.t("احتمال تجاوز") : complete ? I18n.t("نجح الفحص") :
                failed ? I18n.t("راجع الفحص") : dnsLock ? I18n.t("إعداد DNS مقفل") : !active ? I18n.t("غير مفعّلة") : I18n.t("غير مؤكّدة"),complete);
        showValue(dnsSetting,previousFilter ? I18n.t("فلتر سابق") : dnsLock ? (status.compatible ? I18n.t("فلتر محلي مقفل") : I18n.t("مقفلة")) : legacy ? I18n.t("إعداد سابق") :
                inherited ? I18n.t("قيد سابق") : I18n.t("غير مقفلة"),dnsLock && active && !legacy);
        showValue(controls,self ? (policy.isAppControlProtected() ? I18n.t("منع الحذف والإيقاف"):I18n.t("منع الحذف فقط")) :
                policy.isUninstallProtected() ? I18n.t("منع الحذف فقط") : I18n.t("غير مكتملة"),self);
        boolean watching=WatchService.running && WatchService.notificationsAllowed(this);
        showValue(monitoring,watching ? I18n.t("في الخلفية") : active ? I18n.t("عند فتح سِتر") : I18n.t("عند الطلب"),watching);

        boolean triple=policy.multiple(), words=SearchPolicy.enabled(this);
        boolean optional=status.trusted && active && status.enforced && "ready".equals(status.pin);
        boolean canBundle=status.trusted && !legacy && !mustReview && !needsRebuild
                && (!managed || optional) && (missingBrowser ||
                (!triple && offerCompatibility && FullProtection.supportsTriple(policy.dnsPlan())));
        NextStep step=!isOwner ? NextStep.ENROLL : !status.trusted ? NextStep.REVIEW :
                optional && !needsRebuild && !mustReview && !wordUpdates.isEmpty() ? NextStep.UPDATE_WORDS :
                canBundle ? NextStep.TOGETHER : !havePin ? NextStep.PIN :
                mustReview ? NextStep.REVIEW : needsRebuild ? NextStep.REBUILD :
                !active ? NextStep.ENABLE : NextStep.TEST;
        switch(step){
            case TOGETHER: next(step,I18n.t(TOGETHER),!busy);break;
            case UPDATE_WORDS: next(step,I18n.t("تحديث فلتر كلمات البحث"),!busy);break;
            case ENROLL: next(step,I18n.t("ابدأ تفعيل الحماية"),!busy);break;
            case PIN: next(step,I18n.t("إنشاء رمز الحماية"),!busy);break;
            case ENABLE: next(step,I18n.t("تفعيل حجب المواقع"),!busy);break;
            case REBUILD: next(step,I18n.t(REBUILD_LABEL),!busy && available);break;
            case REVIEW: next(step,I18n.t("مراجعة إدارة الجهاز"),!busy);break;
            case TEST: next(step,testing?I18n.t("جارٍ الفحص…"):I18n.t("فحص الحماية"),!busy&&!testing);break;
        }
        setupProgress.setVisibility(complete || step==NextStep.REVIEW ? View.GONE : View.VISIBLE);
        setupProgress.setText(step==NextStep.REBUILD ? I18n.t("تأكيد الرمز   •   ضبط الحجب   •   فحص الاتصال") :
                !isOwner ? I18n.t("١ من ٤   •   إدارة الجهاز   •   تبقّت ٣ خطوات") :
                !havePin ? I18n.t("٢ من ٤   •   رمز الحماية   •   تبقّت خطوتان") :
                !active ? I18n.t("٣ من ٤   •   تشغيل الحماية   •   تبقّت خطوة") :
                I18n.t("٤ من ٤   •   التحقّق من الحماية"));
        dnsOnly.setText(canBundle && !managed?I18n.t("تفعيل حجب المواقع"):"");
        dnsOnly.setVisibility(canBundle && !managed?View.VISIBLE:View.GONE);
        rebuild.setVisibility(available && !status.compatible && step!=NextStep.REBUILD?View.VISIBLE:View.GONE);
        setup.setVisibility(isOwner && step!=NextStep.REVIEW?View.VISIBLE:View.GONE);
        passcode.setText(havePin?I18n.t("تغيير رمز الحماية"):I18n.t("إنشاء رمز الحماية"));
        passcode.setVisibility(step==NextStep.PIN || (canBundle && !havePin)?View.GONE:View.VISIBLE);
        check.setText(testing?I18n.t("جارٍ فحص الشبكة…"):active?I18n.t("فحص الحماية"):I18n.t("فحص الشبكة فقط"));
        check.setEnabled(!busy && !testing);
        check.setVisibility(step==NextStep.TEST?View.GONE:View.VISIBLE);
        compatibility.setVisibility(offerCompatibility && step!=NextStep.REBUILD ? View.VISIBLE:View.GONE);
        compatibility.setText(status.compatible ? I18n.t("إدارة الاتصال الاحتياطي") : I18n.t("الاتصال الاحتياطي"));
        compatibility.setEnabled(!busy);
        multiple.setVisibility(triple || (optional && offerCompatibility)?View.VISIBLE:View.GONE);
        multiple.setText(triple?I18n.t("إدارة الفحص الثلاثي"):I18n.t("تفعيل الفحص الثلاثي"));
        multiple.setEnabled(!busy);
        providers.setVisibility(triple?View.VISIBLE:View.GONE);
        if(triple)providers.setText(getString(R.string.triple_status,DnsVpnService.providerStatus()));
        boolean recorded=words;
        for(Browser browser:Browser.values())if(SearchPolicy.recorded(this,browser))recorded=true;
        browserPanel.setVisibility(optional || recorded?View.VISIBLE:View.GONE);
        for(int i=0;i<browserRows.getChildCount();i++)
            browserRows.getChildAt(i).setEnabled(!busy);
        wordFilter.setVisibility(hasBrowser || recorded?View.VISIBLE:View.GONE);
        wordFilter.setText(recorded?I18n.t("إدارة فلتر كلمات البحث"):I18n.t("تفعيل فلتر كلمات البحث"));
        wordFilter.setEnabled(!busy);
        safeSearch.setVisibility(optional || words?View.VISIBLE:View.GONE);
        searchHint.setVisibility(safeSearch.getVisibility());
        safeSearch.setEnabled(!busy);
        release.setVisibility(isOwner?View.VISIBLE:View.GONE);
        notify.setVisibility(active && !watching?View.VISIBLE:View.GONE);
        for(Button button:new Button[]{setup,diagnosis,passcode,notify,release,guide,rebuild,connection,dnsOnly})button.setEnabled(!busy);
    }
    private void message(String text){
        alert.setText(text);alert.setVisibility(text.isEmpty()?View.GONE:View.VISIBLE);
        if(!text.isEmpty())scroll.post(()->scroll.smoothScrollTo(0,Math.max(0,alert.getBottom()-scroll.getHeight()+ui.dp(65))));
    }
    private AlertDialog guidance(String title,String[][] sections,String yes,Runnable action) {
        ScrollView content=new ScrollView(this);
        content.setLayoutDirection(I18n.layoutDirection());
        LinearLayout body=ui.layout(false);
        body.setPadding(ui.dp(21),ui.dp(19),ui.dp(21),ui.dp(14));
        content.addView(body);
        ui.text(body,title,21,INK,true,0).setAccessibilityHeading(true);
        for(String[] section:sections){
            if(!section[0].isEmpty())ui.text(body,section[0],16,GREEN,true,14).setAccessibilityHeading(true);
            ui.text(body,section[1],15,INK,false,section[0].isEmpty()?10:3);
        }
        AlertDialog.Builder builder=new AlertDialog.Builder(this).setView(content)
                .setPositiveButton(yes==null?I18n.t("حسنًا"):yes,(d,w)->{if(action!=null)action.run();});
        if(action!=null)builder.setNegativeButton(I18n.t("إلغاء"),null);
        AlertDialog dialog=builder.create();
        ui.showDialog(dialog);
        return dialog;
    }
    private void info(String title,String text){
        guidance(title,new String[][]{{"",text}},null,null);
    }
    private void confirm(String title,String text,String yes,Runnable action){
        guidance(title,new String[][]{{"",text}},yes,action);
    }
    private void checkRoute(){
        message("");requestedCheck=true;
        checkWordUpdates();
        refresh();checks.now();scroll.smoothScrollTo(0,0);
    }
    private void diagnose(){
        confirm(I18n.t("هل يمكن لتطبيق تجاوز الحجب؟"),I18n.t("يرسل سِتر طلبًا واحدًا إلى خادم Google DNS المشفّر لمعرفة عنوان نطاق الاختبار الآمن badexample.com. قد يرى المزوّد عنوان الإنترنت الخاص بك إذا وصله الطلب. لن نفتح الموقع أو نغيّر الإعدادات."),I18n.t("إجراء الاختبار"),()->{
            RouteChecks.Route route=checks.route();
            if(route.network==null){message(I18n.t("لا توجد شبكة نشطة."));return;}
            boolean[] reached=new boolean[1];
            work(()->reached[0]=IndependentCheck.answered(route.network),()->{
                if(!route.matches(checks.route())){message(I18n.t("تغيّرت الشبكة. أعد الفحص."));return;}
                if(reached[0])checks.noteIndependentAnswer(route);
                render();
                info(reached[0]?I18n.t("رصدنا طريقة لتجاوز الحجب"):I18n.t("لم يصل عنوان نطاق الاختبار"),reached[0]?
                     I18n.t("حصل مسار HTTPS مستقل على عنوان نطاق الاختبار. يمكن لبعض التطبيقات تجاوز الفلتر."):
                     I18n.t("قد يكون خادم Google محجوبًا أو غير متاح. لا تكفي هذه النتيجة لإثبات منع كل طرق التجاوز."));
            });
        });
    }
    private void create(boolean returnToWizard){
        PinDialog.show(this,PinDialog.Mode.CREATE,()->{refresh(); if(returnToWizard)enroll();});
    }
    private void startSetup(){
        // MAX generates and confirms a new paper code once. Existing codes always require verification.
        if(Enrollment.verifiedOwner(this) && !policy.isManaged() && !policy.hasInheritedDnsRestriction())
            consentToProtection();
        else create(true);
    }
    private void enroll(){
        if(WORKING.get() || isFinishing() || isDestroyed())return;
        new OwnershipWizard(this).show(policy,pin.exists(),this::startSetup,
                ()->PinDialog.show(this,PinDialog.Mode.VERIFY,I18n.t("تأكيد الموافقة على طلب النقل"),
                        I18n.t("تُسجَّل موافقتك محليًا لمدة ١٥ دقيقة. الرجوع إلى المدير السابق غير مضمون."),
                        ()->work(()->Enrollment.prepare(getApplicationContext()),this::launchManager)),
                this::launchManager,this::togglePolicy,this::removeInherited,this::checkRoute,this::enroll,this::requestRebuild);
    }
    private void launchManager() {
        if (!Enrollment.pending(this) || EnrollmentIdentity.manager(this) != EnrollmentIdentity.Manager.ANDOFF_VERIFIED) {
            message(I18n.t("انتهت المهلة أو تغيّرت حالة الإدارة. أعد فحص الملكية."));
            return;
        }
        try {
            Intent open = getPackageManager().getLaunchIntentForPackage(EnrollmentIdentity.ANDOFF);
            if (open == null || open.getComponent() == null
                    || !EnrollmentIdentity.ANDOFF.equals(open.getComponent().getPackageName()))
                throw new IllegalStateException();
            getSystemService(ClipboardManager.class).setPrimaryClip(
                    ClipData.newPlainText("Sitr",EnrollmentIdentity.TARGET));
            awaitingManager = true;
            startActivity(open.setPackage(EnrollmentIdentity.ANDOFF));
        } catch (RuntimeException unavailable) {
            awaitingManager = false;
            message(I18n.t("تعذّر فتح Andoff. أعد فتح دليل التفعيل لمراجعة المكوّن ومتابعة الخطوات يدويًا."));
        }
    }

    private void togglePolicy(){
        if(!Enrollment.verifiedOwner(this)){enroll();return;}
        if(policy.isManaged()){
            PinDialog.show(this,PinDialog.Mode.VERIFY,I18n.t("رفع قيود سِتر"),
                    I18n.t("سيُرفع قفل الشبكة والتطبيق وسيتوقف فحص الشبكة. سيبقى سِتر مديرًا للجهاز حتى تختار «إنهاء إدارة سِتر».")+releaseNote(),
                    ()->work(()->{
                        policy.disable();WatchService.optOut(getApplicationContext());
                    },()->{requestedCheck=false;refresh();message(I18n.t("رُفعت القيود. بقي سِتر مالك الجهاز."));}));
            return;
        }
        if(policy.hasInheritedDnsRestriction()){enroll();return;}
        consentToProtection();
    }
    private String releaseNote(){
        return policy.fromDisabled() ? I18n.t(" سيبقى إعداد الاتصال على الوضع التلقائي بعد رفع القفل.") : "";
    }
    private boolean canChangeOptions() {
        return visible && !WORKING.get() && !promptOpen() && approvedDns==null && !isFinishing() &&
                !isDestroyed() && pin.readyForSetup() && Enrollment.verifiedOwner(this);
    }

    private void search() {
        if(!canChangeOptions())return;
        SitrSearch.show(this);
    }

    // A read-only check on resume, manual refresh and after an action. Do not
    // query Android's restrictions on the UI thread or on every network tick.
    private void checkWordUpdates() {
        int generation=++wordCheck;
        if(!visible)return;
        var app=getApplicationContext();
        WORK.execute(()->{
            var states=SearchPolicy.recordedStates(app);
            var installed=java.util.EnumSet.noneOf(Browser.class);
            for(Browser browser:Browser.values()) {
                if(!SearchPolicy.available(app,browser))continue;
                installed.add(browser);
                // An unrecorded browser can already have another administrator’s rules.
                if(!states.containsKey(browser))states.put(browser,SearchPolicy.inspect(app,browser));
            }
            main.post(()->{
                if(generation!=wordCheck || !visible || isFinishing() || isDestroyed())return;
                browserRows.removeAllViews();
                hasBrowser=!installed.isEmpty();
                missingBrowser=false;
                wordUpdates.clear();
                for(Browser browser:Browser.values()) {
                    var state=states.getOrDefault(browser,SearchPolicy.Status.OFF);
                    if(!installed.contains(browser) && !states.containsKey(browser))continue;
                    if(installed.contains(browser) && state==SearchPolicy.Status.CURRENT) {
                        menu(browserRows,browser.label+"  ·  "+I18n.t("القواعد محفوظة")+"  ·  "+I18n.t("اختبار"),
                                R.drawable.ic_scan,()->{
                            if(canChangeOptions() && SearchPolicy.available(this,browser))
                                SitrSearch.test(this,browser);
                        });
                    } else {
                        String label=installed.contains(browser)?filterState(state):
                                I18n.t("قواعد محفوظة والمتصفّح غير متاح");
                        ui.text(browserRows,browser.label+"  ·  "+label,14,MUTED,false,10);
                    }
                    if(!installed.contains(browser))continue;
                    if(state==SearchPolicy.Status.OFF)missingBrowser=true;
                    if(state==SearchPolicy.Status.UPDATE || state==SearchPolicy.Status.MISSING)
                        wordUpdates.put(browser,state);
                }
                if(browserRows.getChildCount()==0)
                    ui.text(browserRows,I18n.t("المتصفّح غير متاح. ثبّته أو فعّله ثم أعد الفحص.")+" (Chrome / Brave / Edge)",14,MUTED,false,10);
                render();
            });
        });
    }

    private void updateSavedWords() {
        if(!canChangeOptions() || wordUpdates.isEmpty())return;
        var expected=new java.util.EnumMap<>(wordUpdates);
        var names=new java.util.ArrayList<String>();
        for(Browser browser:expected.keySet())names.add(browser.label);
        String title=I18n.t("تحديث فلتر كلمات البحث")+"  ·  "+String.join(" / ",names);
        PinDialog.show(this,PinDialog.Mode.VERIFY,title,
                I18n.t("تُحدَّث قواعد المتصفّحات المذكورة فقط. لا تتغيّر إعدادات الشبكة."),()->{
            if(!canChangeOptions())return;
            work(()->policy.updateSearchFilters(expected),()->message(I18n.t("حُفظت القواعد. اختبر الحجب في كل متصفّح.")));
        });
    }

    private void openWordSettings() {
        Browser single=null;
        for(Browser browser:Browser.values()) {
            if(!SearchPolicy.available(this,browser) && !SearchPolicy.recorded(this,browser))continue;
            if(single!=null){requestWordFilter();return;}
            single=browser;
        }
        inspectWords(single);
    }

    private void requestWordFilter() { inspectWords(null); }

    private void inspectWords(Browser selected) {
        if(!canChangeOptions())return;
        var status=new java.util.EnumMap<Browser,SearchPolicy.Status>(Browser.class);
        work(()->{
            for(Browser browser:Browser.values()) {
                if(selected!=null && browser!=selected)continue;
                if(SearchPolicy.available(this,browser) || SearchPolicy.recorded(this,browser))
                    status.put(browser,SearchPolicy.inspect(this,browser));
            }
        },()->wordFilterDialog(selected,status));
    }

    private String filterState(SearchPolicy.Status status) {
        return switch(status) {
            case OFF -> I18n.t("فلتر الكلمات غير مفعّل");
            case MISSING -> I18n.t("قواعد سِتر مفقودة في أندرويد");
            case UPDATE -> I18n.t("القواعد بحاجة إلى تحديث");
            case CURRENT -> I18n.t("تطابقت القواعد في أندرويد");
            case CONFLICT -> I18n.t("توجد سياسة حجب أخرى");
            case UNKNOWN -> I18n.t("تعذّر فحص القواعد");
        };
    }

    private void wordFilterDialog(Browser selected,java.util.Map<Browser,SearchPolicy.Status> statuses) {
        if(!canChangeOptions())return;
        ScrollView panel=new ScrollView(this);
        panel.setLayoutDirection(I18n.layoutDirection());
        LinearLayout body=ui.layout(false);
        body.setPadding(ui.dp(20),ui.dp(18),ui.dp(20),ui.dp(8));
        panel.addView(body);
        AlertDialog dialog=new AlertDialog.Builder(this).setView(panel)
                .setNegativeButton(selected==null?I18n.t("إغلاق"):I18n.t("رجوع"),(d,w)->{
                    d.dismiss();
                    if(selected!=null)requestWordFilter();
                }).create();
        ui.text(body,selected==null?I18n.t("فلتر كلمات البحث"):I18n.t("فلتر الكلمات في ")+selected.label,
                21,INK,true,0).setAccessibilityHeading(true);
        if(selected==null) {
            ui.text(body,I18n.t("فلتر المواقع وحده لا يحجب كلمات البحث. اختر المتصفّح وفعّل قواعده برمزك، ثم اختبر الحجب."),15,MUTED,false,7);
            for(Browser browser:Browser.values()) {
                boolean available=SearchPolicy.available(this,browser), saved=SearchPolicy.recorded(this,browser);
                ui.divider(body,7);
                if(!available && !saved) {
                    ui.text(body,browser.label+I18n.t("  •  غير مثبّت أو معطّل"),15,MUTED,false,12);
                    continue;
                }
                String status=!available?I18n.t("قواعد محفوظة والمتصفّح غير متاح"):
                        filterState(statuses.getOrDefault(browser,SearchPolicy.Status.UNKNOWN));
                menu(body,browser.label+"  •  "+status,R.drawable.ic_globe,()->{
                    dialog.dismiss();
                    inspectWords(browser);
                });
            }
            ui.divider(body,7);
            ui.text(body,I18n.t("لا تشمل القواعد تطبيق Google أو Samsung Internet أو المتصفّحات الأخرى. لفحص العبارة على الهاتف اختر «بحث عبر سِتر»."),14,MUTED,false,12);
            menu(body,I18n.t("بحث عبر سِتر"),R.drawable.ic_scan,()->{dialog.dismiss();search();});
        } else {
            boolean available=SearchPolicy.available(this,selected), saved=SearchPolicy.recorded(this,selected);
            boolean update=saved && SearchPolicy.needsUpdate(this,selected);
            SearchPolicy.Status live=statuses.getOrDefault(selected,SearchPolicy.Status.UNKNOWN);
            if(available) {
                ui.text(body,filterState(live),16,live==SearchPolicy.Status.CURRENT?GREEN:INK,true,10);
                String note=switch(live) {
                    case OFF -> I18n.t("تحجب القواعد روابط تطابق مسارات أو عبارات بحث محدّدة عبر المواقع. قد يعرض المتصفّح محتوى يُحمّل لاحقًا. تُفحص الصور داخل سِتر فقط.");
                    case UPDATE -> I18n.t("حدّث القواعد برمزك لتوسيع حجب الروابط وعبارات البحث عبر المواقع.");
                    case MISSING -> I18n.t("لم نجد القواعد التي سجّلها سِتر. أعد تطبيقها برمزك.");
                    case CONFLICT -> I18n.t("لن يغيّر سِتر قائمة الحجب الموجودة. راجع سياسات المتصفّح.");
                    case UNKNOWN -> I18n.t("أعد فتح الشاشة للمحاولة من جديد.");
                    case CURRENT -> I18n.t("تحقّق سِتر من ١٠٠٠ قاعدة في أندرويد. اختبر استجابة المتصفّح نفسه في تبويب جديد.");
                };
                ui.text(body,note,15,MUTED,false,8);
                if(live==SearchPolicy.Status.CURRENT)ui.button(body,I18n.t("اختبار حجب الكلمات"),GREEN,Color.WHITE,()->{
                    dialog.dismiss();
                    if(canChangeOptions() && SearchPolicy.available(this,selected))SitrSearch.test(this,selected);
                });
                String action=!saved?I18n.t("تفعيل القواعد"):live==SearchPolicy.Status.UPDATE?I18n.t("تحديث القواعد"):I18n.t("إعادة تطبيق القواعد");
                if(live!=SearchPolicy.Status.CONFLICT && live!=SearchPolicy.Status.UNKNOWN)
                    ui.button(body,action+I18n.t(" بالرمز"),FAINT,GREEN,()->{
                    dialog.dismiss();
                    changeWords(selected,saved,update,true,action);
                });
            } else {
                ui.text(body,I18n.t("المتصفّح غير متاح. ثبّته أو فعّله ثم أعد الفحص."),15,MUTED,false,8);
            }
            if(saved)menu(body,I18n.t("إيقاف الفلتر بالرمز"),R.drawable.ic_leave,()->{
                dialog.dismiss();
                changeWords(selected,true,update,false,I18n.t("إيقاف الفلتر"));
            });
        }
        confirmation=new java.lang.ref.WeakReference<>(dialog);
        ui.showDialog(dialog);
    }

    private void changeWords(Browser browser,boolean saved,boolean update,boolean enable,String action) {
        if(!canChangeOptions())return;
        String note=enable?I18n.t("سيحفظ سِتر قواعد حجب عبارات البحث لهذا المتصفّح وحده. قد تُحجب بعض العبارات السليمة."):
                I18n.t("سيرفع سِتر قواعده عن هذا المتصفّح فقط. تبقى قواعد المتصفّحات الأخرى وفلترة المواقع كما هي.");
        PinDialog.show(this,PinDialog.Mode.VERIFY,action+I18n.t(" في ")+browser.label,note,()->{
            if(!canChangeOptions())return;
            if(SearchPolicy.recorded(this,browser)!=saved || (saved && SearchPolicy.needsUpdate(this,browser)!=update)) {
                message(I18n.t("تغيّرت حالة قواعد البحث. راجعها مجددًا."));
                return;
            }
            work(()->policy.setSearchFilter(enable,browser),()->{
                if(enable)inspectWords(browser);
                else message(I18n.t("أوقفنا فلتر الكلمات في ")+browser.label+I18n.t(" فقط."));
            });
        });
    }

    private static final String MULTI_INFO="يرسل سِتر أسماء النطاقات مشفّرة إلى CleanBrowsing وCloudflare Family وAdGuard Family. إذا انقطع اتصال CleanBrowsing يجيب AdGuard Family مؤقتًا بعد التحقّق من الحجب والبحث الآمن وتقييد يوتيوب.";
    private static final String MULTI_LIMIT="يكفي منع صريح من أحد المزوّدين للحجب. قد تُحجب إعلانات ومتتبّعات أيضًا. إذا تعذّر التحقّق قد يتوقف التصفّح. لا يفحص هذا الخيار الصور داخل الصفحة.";

    private void requestTogether() {
        if(!visible || WORKING.get() || promptOpen() || approvedDns!=null || isFinishing() || isDestroyed())return;
        FullProtection plan=new FullProtection(this,policy);
        if(!plan.applies(this,policy)){message(I18n.t("تغيّرت حالة الحماية. أعد الفحص والطلب."));return;}
        String network=plan.triple?I18n.t(MULTI_INFO):
                I18n.t("يضبط سِتر DNS الخاص على فلتر CleanBrowsing العائلي. تصله أسماء المواقع مشفّرة. ");
        String locks=plan.triple?I18n.t("يعمل VPN محلي دائم ويقفل إعدادات VPN وDNS وحذف سِتر وإيقافه. لا يمكن تشغيل VPN آخر وقد ينقطع الإنترنت عند تعذّر الاتصال. ارفع القيود برمزك."):
                (Build.VERSION.SDK_INT<30?I18n.t("بعد نجاح الفحص يقفل سِتر إعدادات DNS ويمنع حذفه. لا يضمن أندرويد 10 منع إيقافه أو مسح بياناته."):
                        I18n.t("بعد نجاح الفحص يقفل سِتر إعدادات DNS ويمنع حذفه وإيقافه إجباريًا ومسح بياناته."));
        if(!plan.triple && !plan.managed)locks+=" "+dnsChange(plan.dns)+I18n.t("قد يتوقف التصفّح إذا منعت شبكة جديدة الاتصال بالخادم. غيّر الشبكة أو ارفع القيود برمزك. يمكن لسِتر تنبيهك إذا سمحت بالإشعارات.");
        String browsers=plan.names();
        AlertDialog prompt=guidance(I18n.t(TOGETHER),new String[][]{
                {plan.triple?I18n.t("الفحص الثلاثي"):I18n.t("حجب المواقع"),network+" "+getString(R.string.family_search)},
                {browsers.isEmpty()?I18n.t("تفعيل تنبيهات الشبكة"):browsers,
                    browsers.isEmpty()?I18n.t("فلتر الكلمات غير مفعّل")+" (Chrome / Brave / Edge)":
                    I18n.t("قواعد البحث للمتصفّحات المتاحة وتنبيهات الشبكة بإذنك. فحص الصور داخل سِتر فقط.")},
                {I18n.t("قفل الإعدادات"),locks}
        },I18n.t("أوافق وأتابع بالرمز"),()->{
            if(!visible || WORKING.get() || !plan.applies(this,policy)){refresh();return;}
            PinDialog.show(this,PinDialog.Mode.MAX,I18n.t(TOGETHER),"",()->{
                if(!visible || WORKING.get() || !pin.readyForSetup() || !plan.applies(this,policy)){
                    message(I18n.t("تغيّرت حالة التفعيل. أعد المحاولة."));return;
                }
                approvedTogether=plan;
                approveNetwork(plan.dns,false);
            });
        });
        confirmation=new java.lang.ref.WeakReference<>(prompt);
    }

    private void requestMultiple() {
        if(!canChangeOptions())return;
        if(!policy.isCompatibility()) { requestCompatibility(true);return; }
        boolean enabled=policy.multiple();
        String title=enabled?I18n.t("إيقاف الفحص الثلاثي"):I18n.t("تفعيل الفحص الثلاثي");
        guidance(title,new String[][]{
            {I18n.t("خصوصية الاتصال"),I18n.t(MULTI_INFO)},{I18n.t("عند تعذّر الاتصال"),I18n.t(MULTI_LIMIT)},
            {I18n.t("الإيقاف بالرمز"),I18n.t("عند إيقاف الفحص الثلاثي يبقى الاتصال المحلي وفلتر CleanBrowsing مفعّلين.")}
        },enabled?I18n.t("إيقاف بالرمز"):I18n.t("تفعيل بالرمز"),()->
            PinDialog.show(this,PinDialog.Mode.VERIFY,title,"",()->{
                if(!canChangeOptions() || policy.multiple()!=enabled)return;
                work(()->policy.setMultiple(!enabled),this::checkRoute);
            }));
    }

    private void requestCompatibility(){ requestCompatibility(false); }
    private void requestCompatibility(boolean addMultiple){
        if (WORKING.get() || promptOpen() || approvedDns!=null || isFinishing() || isDestroyed()) return;
        if (Build.VERSION.SDK_INT<30 || !Enrollment.verifiedOwner(this)) { enroll(); return; }
        final boolean managed = policy.isManaged(), retry = policy.isCompatibility();
        if (managed && !pin.exists()) { enroll(); return; }
        final Policy.DnsPlan plan = policy.dnsPlan();
        if (plan.mode!=Policy.DnsSetup.AUTOMATIC && plan.mode!=Policy.DnsSetup.SITR_HOST) {
            message(I18n.t("لم نغيّر خادمك. يتطلّب هذا الوضع DNS التلقائي أو خادم CleanBrowsing العائلي."));
            return;
        }
        boolean triple=addMultiple || policy.multiple();
        guidance(addMultiple?I18n.t("الفحص الثلاثي والاتصال الاحتياطي"):retry?I18n.t("إدارة الاتصال الاحتياطي"):I18n.t("الاتصال الاحتياطي المشفّر"),new String[][]{
            {triple?I18n.t("فحص النطاقات"):I18n.t("فلتر العائلة نفسه"),triple?I18n.t(MULTI_INFO)+" "+I18n.t(MULTI_LIMIT):I18n.t("يتحقق سِتر من الحجب والبحث الآمن وتقييد يوتيوب. إذا تعذّر الاتصال عبر 853 ينتقل إلى HTTPS عبر 443 ويعيد تجربة المسار الأول لاحقًا.")},
            {I18n.t("موافقتك على VPN محلي دائم"),I18n.t("تمرّ اتصالات التطبيقات داخل الهاتف عبر سِتر. ")+(triple?"":I18n.t("تذهب أسماء المواقع مشفّرة إلى CleanBrowsing. "))+I18n.t("لا نرسل تصفّحك إلى خادم VPN ولا نحفظ سجلًّا.")},
            {I18n.t("قفل الاتصال"),I18n.t("يقفل سِتر إعدادات VPN وDNS وحذف التطبيق وإيقافه. بعد تأكيد القفل يضبط DNS الخاص على «تلقائي» ليستخدم أندرويد المحلّل المحلي. عند توقف الفلتر قد يتعطل الإنترنت حتى عودة الاتصال أو فتح الهاتف بعد إعادة التشغيل.")},
            {I18n.t("قبل المتابعة"),I18n.t("لا يمكن تشغيل VPN آخر بالتزامن. بعض خدمات النظام مستثناة من قفل أندرويد، وقد تستخدم تطبيقات خوادمها الخاصة. قد تُحتسب رسوم إذا انتقل الهاتف إلى البيانات.")},
            {I18n.t("التحكم برمزك"),I18n.t("لإيقاف الوضع ورفع القيود اختر «مراجعة إدارة الجهاز» ثم «رفع قيود سِتر بالرمز». احفظ الرمز خارج الهاتف.")}
        },retry?I18n.t("إعادة التحقق بالرمز"):I18n.t("أوافق وأتابع بالرمز"),()->{
            if (WORKING.get() || policy.isManaged()!=managed || policy.isCompatibility()!=retry) return;
            PinDialog.show(this,PinDialog.Mode.MAX,addMultiple?I18n.t("تأكيد الفحص الثلاثي والاتصال الاحتياطي"):I18n.t("تأكيد الاتصال الاحتياطي"),"",()->{
                if (!visible || WORKING.get() || !pin.readyForSetup() || !Enrollment.verifiedOwner(this)) return;
                message(I18n.t("نتحقّق من مساري الفلتر وقفل الاتصال. قد يستغرق الفحص نحو دقيقة."));
                checks.discardResult();
                work(()->{
                    try {
                        policy.enableCompatibility(plan,managed,retry);
                        if(addMultiple)policy.setMultiple(true);
                    }
                    finally { main.post(checks::discardResult); }
                    WatchService.resumeIfRequested(getApplicationContext());
                },this::checkRoute);
            });
        });
    }
    private void requestRebuild(){
        if (WORKING.get() || promptOpen() || approvedDns!=null || isFinishing() || isDestroyed())return;
        if (policy.isCompatibility()) { requestCompatibility(); return; }
        if (!Enrollment.verifiedOwner(this) || !policy.isManaged() || !pin.exists()
                || "unknown".equals(SetupStatus.pinState(pin))) {
            refresh();
            return;
        }
        consentToProtection(true);
    }
    private void consentToProtection(){consentToProtection(false);}
    private void consentToProtection(boolean repairing){
        Policy.DnsPlan dns=policy.dnsPlan();
        if(dns.mode==Policy.DnsSetup.UNAVAILABLE){
            message(I18n.t("تعذّر على سِتر قراءة إعداد الاتصال بأمان. لم نغيّر شيئًا. أعد المحاولة."));
            return;
        }
        if(policy.isManaged()!=repairing || (repairing && !pin.exists())){refresh();return;}
        boolean legacy=repairing && (policy.isLegacyVpn() || policy.isLegacyVpnSelected());
        if(repairing) {
            String action=dns.isPreviousFilter() ? I18n.t("سيستبدل سِتر الفلتر السابق بفلتر CleanBrowsing العائلي ويحافظ على إعداد الاتصال الأصلي لفك القفل.") :
                    legacy ? I18n.t("يزيل سِتر اتصال الإصدار القديم إن بقي ويضبط فلتر CleanBrowsing العائلي على شبكتك العادية. لن يعيد تشغيل VPN.") :
                    I18n.t("يراجع سِتر خادم CleanBrowsing العائلي وقفل إعدادات DNS وحماية التطبيق. يصلح القيود الناقصة ويترك الإعدادات السليمة كما هي.");
            AlertDialog prompt=guidance(I18n.t(REBUILD_LABEL),new String[][]{
                    {I18n.t("ما الذي سيتغيّر؟"),action+" "+getString(R.string.family_search)},
                    {I18n.t("ماذا سيبقى؟"),I18n.t("تبقى إدارة سِتر وحساباتك وبياناتك محفوظة. أدخل رمز الورقة على الهاتف فقط.")},
                    {I18n.t("قبل تأكيد النجاح"),I18n.t("نختبر التصفّح والحجب. إن تعذّر الوصول إلى الخادم فقد يتوقف التصفّح. جرّب شبكة أخرى أو ارفع القيود برمزك.")}
                },I18n.t("متابعة بالرمز"),()->authorizePlan(dns,true));
            confirmation=new java.lang.ref.WeakReference<>(prompt);
            return;
        }
        String change=dnsChange(dns);
        guidance(I18n.t("قبل تفعيل حجب المواقع"),new String[][]{
            {I18n.t("شبكتك العادية"),I18n.t("سيعمل هاتفك على شبكة الواي فاي أو بيانات الهاتف مباشرة، دون نفق أو تغيير عنوانك.")},
            {I18n.t("حجب المواقع"),change+I18n.t("يضبط سِتر DNS الخاص على فلتر CleanBrowsing العائلي. تصله أسماء المواقع مشفّرة. ")+getString(R.string.family_search)+I18n.t(" قد تتجاوزه تطبيقات تستخدم VPN أو DNS مستقلًا.")},
            {I18n.t("قفل الإعدادات"),Build.VERSION.SDK_INT<30
                    ? I18n.t("بعد نجاح الفحص يقفل سِتر إعدادات DNS ويمنع حذفه. لا يضمن أندرويد 10 منع إيقافه أو مسح بياناته.")
                    : I18n.t("بعد نجاح الفحص يقفل سِتر إعدادات DNS ويمنع حذفه وإيقافه إجباريًا ومسح بياناته.")},
            {I18n.t("رمز الورقة"),I18n.t("قد يتوقف التصفّح إذا منعت شبكة جديدة الاتصال بالخادم. غيّر الشبكة أو ارفع القيود برمزك. يمكن لسِتر تنبيهك إذا سمحت بالإشعارات.")}
        },
            I18n.t("أوافق وأتابع"),()->authorizePlan(dns,false));
    }
    private String dnsChange(Policy.DnsPlan dns) {
        return dns.mode==Policy.DnsSetup.OTHER_HOST
                ? I18n.t("سيُحفظ خادمك السابق على الهاتف لاستعادته عند فك القفل. ")
                : dns.mode==Policy.DnsSetup.OFF || dns.mode==Policy.DnsSetup.UNSET || policy.fromDisabled()
                ? I18n.t("عند رفع القفل أو تعذّر إكمال الضبط سيُستخدم الوضع التلقائي بدل الإيقاف. ") : "";
    }
    private void authorizePlan(Policy.DnsPlan dns,boolean repairing){
        if (WORKING.get() || policy.isManaged()!=repairing || !Enrollment.verifiedOwner(this)
                || (repairing && !pin.exists())){refresh();return;}
        PinDialog.show(this,PinDialog.Mode.MAX,repairing?I18n.t("تأكيد إعادة بناء الحماية"):I18n.t("تأكيد حجب المواقع"),"",()->{
            if(!Enrollment.verifiedOwner(this) || policy.isManaged()!=repairing
                    || !pin.readyForSetup()){message(I18n.t("تغيّرت حالة التفعيل. أعد المحاولة."));return;}
            approveNetwork(dns,repairing);
        });
    }
    private void approveNetwork(Policy.DnsPlan dns,boolean repairing){
        approvedDns=dns;
        approvedRebuild=repairing;
        authorizedUntil=SystemClock.elapsedRealtime()+120000;
        if(!repairing && Build.VERSION.SDK_INT>=33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},ASK_NOTICE);
        } else applyApproved();
    }
    @Override public void onRequestPermissionsResult(int code,String[] names,int[] results){
        super.onRequestPermissionsResult(code,names,results);
        if(code==ASK_NOTICE && approvedDns!=null)applyApproved();
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==NOTICE_SETTINGS) {
            long expiry=noticeUntil;
            noticeUntil=0;
            if(expiry>SystemClock.elapsedRealtime() && !WORKING.get() && Enrollment.verifiedOwner(this)
                    && pin.readyForSetup() && policy.hasFilter() && WatchService.notificationsAllowed(this)
                    && !WatchService.optIn(this))message(I18n.t("لم تبدأ المراقبة. راجع إذن الإشعارات."));
            return;
        }
        if(request==ActivationGuideActivity.REQUEST) {
            if(result==RESULT_OK)enroll();
            return;
        }
        if(request==SHOW_GUIDE){
            if(result==RESULT_OK)enroll();
            else if(result==WelcomeActivity.CHECK_NETWORK && !WORKING.get())checkRoute();
            return;
        }
    }
    private void applyApproved(){
        Policy.DnsPlan plan=approvedDns;
        FullProtection together=approvedTogether;
        approvedTogether=null;
        boolean repairing=approvedRebuild;
        boolean valid=plan!=null && authorizedUntil>SystemClock.elapsedRealtime() && pin.exists()
                && !pin.needsUpgrade() && Enrollment.verifiedOwner(this);
        approvedDns=null;
        approvedRebuild=false;
        authorizedUntil=0;
        if(!valid){message(I18n.t("انتهت مهلة الإذن. أعد التفعيل بالرمز."));return;}
        if(together!=null) {
            message(I18n.t("أبقِ سِتر مفتوحًا ريثما نتحقّق من الإعدادات."));
            checks.discardResult();
            String[] note={""};
            work(()->{
                try { note[0]=together.apply(getApplicationContext(),policy); }
                finally { main.post(checks::discardResult); }
            },()->{checkRoute();message(note[0]);});
            return;
        }
        message(repairing ? I18n.t("نراجع القيود ونفحص التصفّح والحجب. أبقِ سِتر مفتوحًا.") :
                I18n.t("نختبر التصفّح والحجب قبل قفل إعدادات DNS. أبقِ سِتر مفتوحًا."));
        checks.discardResult();
        work(()->{
            try {
                if (repairing) policy.rebuildDnsOnly(plan);
                else policy.enableDnsOnly(plan,false);
            } catch(Exception failure){
                if(!policy.isManaged())WatchService.optOut(getApplicationContext());
                throw failure;
            } finally {
                main.post(checks::discardResult);
            }
            if (repairing) WatchService.resumeIfRequested(getApplicationContext());
            else WatchService.optIn(getApplicationContext());
        },()->{message("");checkRoute();});
    }
    private void removeInherited(){
        if(!pin.exists()){create(true);return;}
        if(!Enrollment.verifiedOwner(this) || !policy.hasInheritedDnsRestriction())return;
        PinDialog.show(this,PinDialog.Mode.VERIFY,I18n.t("رفع قيد DNS السابق"),
                I18n.t("سيصبح تغيير DNS ممكنًا إن لم يفرضه مدير آخر. يبقى عنوان الخادم الحالي وتظل القيود الأخرى كما هي."),
                ()->work(policy::removeInheritedDnsRestriction,this::enroll));
    }
    private void allowNotifications(){
        PinDialog.show(this,PinDialog.Mode.VERIFY,()->{
            if(!policy.hasFilter())return;
            if(!WatchService.notificationsAllowed(this)){
                noticeUntil=SystemClock.elapsedRealtime()+120000;
                try{startActivityForResult(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName()),NOTICE_SETTINGS);}
                catch(RuntimeException ignored){noticeUntil=0;message(I18n.t("افتح إشعارات سِتر من إعدادات أندرويد."));}
                return;
            }
            if(!WatchService.optIn(this))message(I18n.t("لم تبدأ المراقبة. راجع إذن الإشعارات."));
        });
    }
    private void releaseOwner(){
        if(!pin.exists()){create(true);return;}
        if(policy.hasInheritedDnsRestriction()){enroll();return;}
        confirm(I18n.t("إنهاء إدارة سِتر"),
            I18n.t("ستتوقف الحماية، وقد تُرفع قيود انتقلت من مدير سابق. لن يعود المدير السابق تلقائيًا، وقد يتطلّب التسجيل مجددًا جهازًا جديدًا.\n\nلن يمسح سِتر بياناتك. يخصّص أندرويد هذا الإجراء للاختبار وقد يرفضه جهازك."),
            I18n.t("متابعة"),()->PinDialog.show(this,PinDialog.Mode.VERIFY,I18n.t("تأكيد إنهاء الإدارة"),
                I18n.t("أدخل رمز الحماية لإنهاء إدارة سِتر وإيقاف حجب المواقع وفحص الشبكة.")+releaseNote(),()->work(()->{
                    if(!Enrollment.verifiedOwner(this))throw new IllegalStateException(I18n.t("لم تتأكد إدارة سِتر."));
                    policy.releaseOwner();Enrollment.reset(this);
                    WatchService.optOut(getApplicationContext());
                },()->{requestedCheck=false;refresh();message(I18n.t("انتهت إدارة سِتر للجهاز."));})));
    }
    private interface Task{void run() throws Exception;}
    private void work(Task task,Runnable success){
        if(!WORKING.compareAndSet(false,true))return;
        refresh();
        WORK.execute(()->{
            String failure=null;
            try{task.run();}catch(Exception problem){
                failure=problem instanceof IllegalStateException && problem.getMessage()!=null ?
                    problem.getMessage():I18n.t("تعذّر إكمال الطلب. راجع حالة الإدارة والاتصال.");
            }
            String result=failure;
            main.post(()->{
                WORKING.set(false);
                if(isDestroyed()||isFinishing())return;
                refresh();message(result==null?"":result);
                checkWordUpdates();
                if(result==null&&visible)success.run();
            });
        });
    }
}
