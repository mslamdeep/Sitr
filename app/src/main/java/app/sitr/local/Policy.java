package app.sitr.local;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Looper;
import android.os.UserManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Called by MainActivity after local authentication. No component enables policies on boot. */
public final class Policy {
    public static final String HOST = "family-filter-dns.cleanbrowsing.org";
    // Base64(SHA-256(lowercase ASCII hostname)) of Sitr 0.5.1's provider.
    // Migration identity only. No previous endpoint shipped as a selectable resolver.
    private static final String PRE_FAMILY_ID = "VRcvPt91liyzlwpyh3XvTUnren+lFBYw4bhDdkI8hNc=";
    private static final String FAMILY = "family_filter";
    private static final Object MUTEX = new Object();
    private static final String DNS = UserManager.DISALLOW_CONFIG_PRIVATE_DNS;
    private static final String VPN = UserManager.DISALLOW_CONFIG_VPN;
    private static final String MANAGED = "managed";
    private static final String RESTORE_AUTO = "restore_auto";
    private static final String RESTORE_STRICT = "restore_strict";
    private static final String PREVIOUS_HOST = "previous_dns_host";
    private static final String FROM_DISABLED = "dns_from_disabled";
    private static final String ALWAYS_ON = "always_on";
    // An absent mode flag identifies a version 1 journal, which used the dedicated VPN.
    private static final String DNS_ONLY = "dns_only";
    private static final String COMPATIBLE = "family_compatibility_v1";
    private static final String MULTIPLE = "additional_family_providers_v1";
    private static final String MAXIMUM = "maximum";
    private static final String PREPARED = "maximum_prepared";
    private static final String IN_PROGRESS = "in_progress";
    private static final String APP_CONTROL = "app_control";
    private static final String UNINSTALL = "uninstall";

    private final DevicePolicyManager dpm;
    private final UserManager users;
    private final ConnectivityManager networks;
    private final String app;
    private final ComponentName admin;
    private final SharedPreferences journal;
    private final Context context;

    interface Probe { boolean verify(Network network); }
    private final Probe probe;

    public Policy(Context c) {
        this(c, path -> NetworkProbe.runProtected(c, path).verdict == NetworkProbe.PASS);
    }

    Policy(Context c, Probe verifier) {
        context = c.getApplicationContext();
        probe = verifier;
        dpm = c.getSystemService(DevicePolicyManager.class);
        users = c.getSystemService(UserManager.class);
        networks = c.getSystemService(ConnectivityManager.class);
        app = c.getPackageName();
        admin = new ComponentName(c, AdminReceiver.class);
        journal = c.getSharedPreferences("sitr_owner_policy", Context.MODE_PRIVATE);
    }

    public boolean isAdmin() {
        return dpm != null && dpm.isAdminActive(admin);
    }

    public boolean isOwner() {
        return isAdmin() && dpm.isDeviceOwnerApp(app);
    }

    /** True even after an interrupted change, until authenticated cleanup completes. */
    public boolean isManaged() {
        return journal.getBoolean(MANAGED, false);
    }

    public boolean isDnsOnly() {
        return isManaged() && !isCompatibility() && journal.getBoolean(DNS_ONLY, false);
    }

    boolean isCompatibility() {
        return isManaged() && journal.getBoolean(COMPATIBLE, false);
    }

    boolean hasFilter() { return isDnsOnly() || isCompatibility(); }

    boolean multiple() { return isCompatibility() && journal.getBoolean(MULTIPLE,false); }

    // Options are independent. Neither an upgrade nor a connectivity retry opts in.
    void setMultiple(boolean enabled) {
        synchronized (MUTEX) {
            preflight();
            require(Enrollment.verifiedOwner(context) && new PinStore(context).readyForSetup()
                            && isCompatibility() && (!enabled || isEnforced()),
                    I18n.t("أكمل الاتصال الاحتياطي وتحقق من قفله أولًا."));
            require(journal.edit().putBoolean(MULTIPLE,enabled).commit(), I18n.t("تعذّر حفظ خيار الفحص الثلاثي."));
            DnsVpnService.reloadProviders();
        }
    }

    // Only update browsers covered by the paper-code prompt. Never opt in a new
    // browser or change DNS, VPN or notification settings during this action.
    void updateSearchFilters(java.util.EnumMap<SearchPolicy.Browser,SearchPolicy.Status> approved) {
        synchronized (MUTEX) {
            preflight();
            var targets = new java.util.EnumMap<>(approved);
            String changed = I18n.t("تغيّرت حالة قواعد البحث. راجعها مجددًا.");
            require(!targets.isEmpty(), changed);
            for (var entry : targets.entrySet()) {
                var browser = entry.getKey();
                var state = entry.getValue();
                require((state == SearchPolicy.Status.UPDATE || state == SearchPolicy.Status.MISSING)
                        && SearchPolicy.recorded(context, browser) && SearchPolicy.available(context, browser)
                        && SearchPolicy.inspect(context, browser) == state, changed);
            }
            for (var browser : targets.keySet()) {
                require(SearchPolicy.inspect(context, browser) == targets.get(browser), changed);
                setSearchFilter(true, browser);
                require(SearchPolicy.inspect(context, browser) == SearchPolicy.Status.CURRENT,
                        I18n.t("لم يكتمل تحديث القواعد. أعد فحص الحماية للتحقّق من الإعدادات."));
            }
        }
    }

    void setSearchFilter(boolean enabled, SearchPolicy.Browser browser) {
        synchronized (MUTEX) {
            preflight();
            require(Enrollment.verifiedOwner(context) && new PinStore(context).readyForSetup()
                            && isManaged() && (!enabled || isEnforced()),
                    I18n.t("أكمل إعداد الحماية قبل تغيير فلتر البحث."));
            if (enabled) SearchPolicy.enable(context, browser, true); else SearchPolicy.disable(context, browser);
        }
    }

    /** Includes pre-0.4 builds, interrupted migrations and packages Android already detached. */
    public boolean isLegacyVpn() {
        return isManaged() && !isCompatibility() && (!isDnsOnly() || journal.getBoolean(ALWAYS_ON, false)
                || journal.getBoolean(VPN, false) || journal.getBoolean(MAXIMUM, false)
                || journal.getBoolean(PREPARED, false) || isLegacyVpnSelected());
    }

    /** Android may already have detached the old service on package replacement. */
    public boolean isLegacyVpnSelected() {
        try {
            return !isCompatibility() && isOwner() && app.equals(dpm.getAlwaysOnVpnPackage(admin));
        } catch (RuntimeException unreadable) {
            return false;
        }
    }

    private boolean strict() {
        return dpm.getGlobalPrivateDnsMode(admin) == DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME
                && HOST.equalsIgnoreCase(dpm.getGlobalPrivateDnsHost(admin));
    }

    private boolean automatic() {
        return dpm.getGlobalPrivateDnsMode(admin) == DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC;
    }

    enum DnsSetup { AUTOMATIC, SITR_HOST, PREVIOUS_FILTER, OFF, OTHER_HOST, UNSET, UNAVAILABLE }

    // An unmanaged setting or a provider introduced after Family activation is never
    // ours to migrate, even if the name matches a previous version's filter.
    private boolean previousFilter(String host) {
        if (!isManaged() || journal.getBoolean(FAMILY,false)
                || !(journal.getBoolean(DNS,false) || journal.getBoolean(RESTORE_AUTO,false)
                    || journal.getBoolean(RESTORE_STRICT,false))) return false;
        try {
            byte[] name = host.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
            byte[] id = MessageDigest.getInstance("SHA-256").digest(name);
            return PRE_FAMILY_ID.equals(Base64.getEncoder().encodeToString(id));
        } catch (NoSuchAlgorithmException unavailable) {
            return false;
        }
    }

    // The consent is for this specific configuration, never a later replacement.
    static final class DnsPlan {
        final DnsSetup mode;
        private final String host;
        private DnsPlan(DnsSetup mode, String host) {
            this.mode = mode;
            this.host = host;
        }
        boolean matches(DnsPlan current) {
            return mode != DnsSetup.UNAVAILABLE && mode == current.mode
                    && (host == null ? current.host == null : host.equalsIgnoreCase(current.host));
        }
        boolean needsChange() { return mode != DnsSetup.SITR_HOST; }
        boolean hasProvider() { return host != null; }
        boolean isPreviousFilter() { return mode == DnsSetup.PREVIOUS_FILTER; }
    }

    DnsPlan dnsPlan() {
        try {
            if (!isOwner()) return new DnsPlan(DnsSetup.UNAVAILABLE, null);
            switch (dpm.getGlobalPrivateDnsMode(admin)) {
                case DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC:
                    return new DnsPlan(DnsSetup.AUTOMATIC, null);
                case DevicePolicyManager.PRIVATE_DNS_MODE_OFF:
                    return new DnsPlan(DnsSetup.OFF, null);
                case DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME:
                    String host = dpm.getGlobalPrivateDnsHost(admin);
                    if (host != null && !host.trim().isEmpty())
                        return new DnsPlan(HOST.equalsIgnoreCase(host) ? DnsSetup.SITR_HOST :
                                previousFilter(host) ? DnsSetup.PREVIOUS_FILTER : DnsSetup.OTHER_HOST, host);
                    break;
                case DevicePolicyManager.PRIVATE_DNS_MODE_UNKNOWN:
                    // Some OEMs have no initial selection. A failed read is different.
                    String prior = dpm.getGlobalPrivateDnsHost(admin);
                    if (prior == null || prior.isEmpty()) return new DnsPlan(DnsSetup.UNSET, null);
                    break;
            }
        } catch (RuntimeException unavailable) {
            // Never infer permission to overwrite an unreadable provider.
        }
        return new DnsPlan(DnsSetup.UNAVAILABLE, null);
    }

    boolean fromDisabled() { return journal.getBoolean(FROM_DISABLED, false); }

    private boolean onVpn() {
        Network active = networks.getActiveNetwork();
        NetworkCapabilities caps = active == null ? null : networks.getNetworkCapabilities(active);
        return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
    }

    private boolean restricted(String key) {
        return dpm.getUserRestrictions(admin).getBoolean(key) && users.hasUserRestriction(key);
    }

    public boolean isDnsLocked() {
        try {
            return isOwner() && strict() && restricted(DNS);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** A restriction held by this administrator outside Sitr's own recorded changes. */
    public boolean hasInheritedDnsRestriction() {
        try {
            return !isManaged() && isOwner() && dpm.getUserRestrictions(admin).getBoolean(DNS);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    public boolean canAdoptDns() {
        return hasInheritedDnsRestriction() && isDnsLocked();
    }

    /** Explicit per-package policy, separate from Android's built-in owner protections. */
    public boolean isAppControlProtected() {
        try {
            return Build.VERSION.SDK_INT >= 30 && isOwner()
                    && dpm.getUserControlDisabledPackages(admin).contains(app);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    public boolean isUninstallProtected() {
        try {
            return isOwner() && dpm.isUninstallBlocked(admin, app);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** The installed network policy only. The UI checks connectivity separately. */
    public boolean isEnforced() {
        try {
            return isManaged() && !journal.getBoolean(IN_PROGRESS, false) && policyMatches();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private boolean policyMatches() {
        if (isCompatibility()) return compatibilityLockdown() && automatic();
        return isDnsOnly() && !isLegacyVpn() && journal.getBoolean(DNS, false)
                && isDnsLocked() && appLocksMatch();
    }

    boolean compatibilityLockdown() {
        try {
            if (Build.VERSION.SDK_INT < 30 || !isCompatibility() || !isOwner()
                    || !journal.getBoolean(ALWAYS_ON,false) || !journal.getBoolean(DNS,false)
                    || !journal.getBoolean(VPN,false) || !restricted(DNS) || !restricted(VPN)
                    || !appLocksMatch() || !app.equals(dpm.getAlwaysOnVpnPackage(admin))
                    || !dpm.isAlwaysOnVpnLockdownEnabled(admin)) return false;
            java.util.Set<String> exceptions = dpm.getAlwaysOnVpnLockdownWhitelist(admin);
            return exceptions != null && exceptions.isEmpty();
        } catch (RuntimeException unavailable) { return false; }
    }

    // A failed first validation never drops a previous strict lock. Once we have
    // changed DNS, leave lockdown in place for a PIN-authorized retry or release.
    void enableCompatibility(DnsPlan approved, boolean wasManaged, boolean retry) throws Exception {
        synchronized (MUTEX) {
            preflight();
            require(Build.VERSION.SDK_INT >= 30 && Enrollment.verifiedOwner(context)
                    && new PinStore(context).readyForSetup(), I18n.t("يحتاج الاتصال الاحتياطي إلى أندرويد 11 وإدارة سِتر ورمز الحماية."));
            require(approved != null && approved.matches(dnsPlan()) && isManaged()==wasManaged
                    && isCompatibility()==retry, I18n.t("تغيّرت حالة الحماية. أعد الفحص والطلب."));
            if (retry) {
                require(compatibilityLockdown(), I18n.t("لم يتأكد قفل الاتصال. راجع إدارة سِتر قبل إعادة التفعيل."));
                require(approved.mode==DnsSetup.SITR_HOST || approved.mode==DnsSetup.AUTOMATIC,
                        I18n.t("تغيّر خادم الجهاز. لن يستبدله سِتر."));
                startAndVerifyCompatibility(approved);
                return;
            }
            require(!wasManaged ? !hasInheritedDnsRestriction() :
                    isDnsOnly() && isEnforced(), I18n.t("أكمل حماية سِتر الحالية أولًا."));
            require(approved.mode == DnsSetup.SITR_HOST || approved.mode == DnsSetup.AUTOMATIC,
                    I18n.t("هذا الخيار يتطلّب إعداد DNS التلقائي أو خادم العائلة الحالي. لم نغيّر مزوّدك."));
            require(noOtherVpn() && !users.hasUserRestriction(VPN)
                    && !dpm.getUserRestrictions(admin).getBoolean(VPN), I18n.t("يوجد VPN أو قيد سابق. لن يستبدله سِتر."));
            RouteChecks.Route physical = FamilyRoute.find(networks,false);
            require(physical != null && FamilyTransport.probe(physical.network)!=FamilyTransport.UNAVAILABLE
                    && physical.matches(FamilyRoute.find(networks,false)), I18n.t("تعذّر التحقق من الفلتر عبر 853 و443 على اتصال ثابت. لم نغيّر الحماية."));
            require(noOtherVpn() && approved.matches(dnsPlan()) && (!wasManaged || isEnforced()),
                    I18n.t("تغيّرت الشبكة أو الإعدادات. أعد المحاولة."));
            if (!wasManaged) begin();
            try {
                if (!wasManaged) {
                    protectSelf(APP_CONTROL);
                    protectSelf(UNINSTALL);
                    restrict(DNS);
                }
                require(appLocksMatch() && restricted(DNS), I18n.t("لم يؤكّد أندرويد أقفال الحماية."));
                // Preserve the original user's provider, including a manually chosen Family host.
                SharedPreferences.Editor edit = journal.edit().putBoolean(COMPATIBLE,true)
                        .putBoolean(IN_PROGRESS,true).putBoolean(ALWAYS_ON,true);
                if (approved.mode==DnsSetup.SITR_HOST && !journal.getBoolean(RESTORE_AUTO,false)
                        && !journal.getBoolean(RESTORE_STRICT,false)) {
                    edit.putString(PREVIOUS_HOST,HOST).putBoolean(RESTORE_STRICT,true);
                }
                require(edit.commit(), I18n.t("تعذّر حفظ حالة الاتصال."));
                restrict(VPN);
                require(noOtherVpn() && approved.matches(dnsPlan()), I18n.t("تغيّرت إعدادات الاتصال قبل التفعيل."));
                dpm.setAlwaysOnVpnPackage(admin,app,true,Collections.emptySet());
                startAndVerifyCompatibility(approved);
            } catch (Exception failure) {
                // A write can take effect even if the platform returned an error.
                // Do not remove a lockdown if that could expose plain DNS.
                if (wasManaged && strict()) {
                    if (journal.getBoolean(ALWAYS_ON,false)) releaseLegacyTunnel();
                    clearOwnedRestriction(VPN);
                    require(journal.edit().remove(COMPATIBLE).remove(ALWAYS_ON).remove(IN_PROGRESS).commit(),
                            I18n.t("تعذّرت استعادة وضع DNS السابق. راجع إدارة سِتر."));
                    DnsVpnService.stopApproved();
                } else if (!wasManaged && approved.matches(dnsPlan())) {
                    rollback(failure);
                }
                throw failure;
            }
        }
    }

    private boolean noOtherVpn() {
        return dpm.getAlwaysOnVpnPackage(admin)==null && !dpm.isAlwaysOnVpnLockdownEnabled(admin)
                && !FamilyRoute.hasVpn(networks);
    }

    private void startAndVerifyCompatibility(DnsPlan approved) throws Exception {
        require(compatibilityLockdown(), I18n.t("تعذّر تأكيد VPN الدائم ومنع الاتصال خارجه."));
        context.startForegroundService(new android.content.Intent(context,DnsVpnService.class));
        for (int i=0;i<100 && !DnsVpnService.owns(networks,networks.getActiveNetwork());i++)
            Thread.sleep(200);
        Network path = networks.getActiveNetwork();
        require(approved.matches(dnsPlan()) && DnsVpnService.owns(networks,path)
                        && DnsVpnService.transport()!=FamilyTransport.UNAVAILABLE && compatibilityLockdown(),
                I18n.t("لم يجهز الاتصال العائلي المحلي. راجع الشبكة وأعد المحاولة."));
        // Android strict DoT overrides a VPN's own DNS. Only inside confirmed
        // full-route lockdown can Android use the tunnel's two local DNS addresses.
        if (approved.mode==DnsSetup.SITR_HOST) {
            require(dpm.setGlobalPrivateDnsModeOpportunistic(admin)==DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR,
                    I18n.t("تعذّر استخدام محلّل سِتر المحلي. راجع إعدادات الاتصال."));
        }
        require(compatibilityLockdown() && automatic(), I18n.t("لم تتأكّد حماية الاتصال. أعد المحاولة بالرمز."));
        long until = System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(25);
        for (int attempts=0; attempts<3 && System.nanoTime()<until;) {
            path = networks.getActiveNetwork();
            if (!DnsVpnService.owns(networks,path)) {
                Thread.sleep(300);
                continue;
            }
            attempts++;
            if (probe.verify(path)
                    && path.equals(networks.getActiveNetwork()) && DnsVpnService.owns(networks,path)
                    && compatibilityLockdown() && automatic()) {
                finishFamilySetup();
                return;
            }
            Thread.sleep(500);
        }
        throw new IllegalStateException(I18n.t("لم ينجح فحص التصفّح والحجب معًا. أعد التحقق من الاتصال الاحتياطي أو راجع إدارة الجهاز برمزك."));
    }

    private boolean appLocksMatch() {
        return isUninstallProtected() && (Build.VERSION.SDK_INT < 30 || isAppControlProtected());
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    private void preflight() {
        require(Looper.myLooper() != Looper.getMainLooper(), I18n.t("تعذّر تنفيذ الطلب في الخلفية. أعد المحاولة."));
        require(isOwner(), I18n.t("فعّل إدارة الجهاز أولًا. يتطلّب هذا الخيار أن يكون سِتر مالك الجهاز."));
    }

    // Commit before each device change so recovery also works after process death.
    private void mark(String step) {
        require(journal.edit().putBoolean(step, true).commit(), I18n.t("تعذّر حفظ تغييرات إدارة الجهاز. أعد المحاولة."));
    }

    private void unmark(String step) {
        SharedPreferences.Editor edit = journal.edit().remove(step);
        if (RESTORE_STRICT.equals(step)) edit.remove(PREVIOUS_HOST);
        require(edit.commit(), I18n.t("تعذّر تسجيل رفع القيد. راجع حالة الإدارة وأعد المحاولة."));
    }

    private void protectSelf(String step) {
        boolean control = APP_CONTROL.equals(step);
        if (control && Build.VERSION.SDK_INT < 30) return;
        List<String> packages = null;
        try {
            if (control) {
                packages = dpm.getUserControlDisabledPackages(admin);
                if (packages.contains(app)) return;
                // From Android 14 the getter merges policies from other admins. Never
                // promote a different admin's local packages into our global policy.
                if (Build.VERSION.SDK_INT >= 34 && !packages.isEmpty()) {
                    // The system Device Lock Controller has a separate, local policy on
                    // stock Android. Submit our package alone and verify the resolved
                    // union. Skip unknown sets which might be inherited owner policy.
                    if (!packages.equals(Collections.singletonList("com.android.devicelockcontroller"))) return;
                    packages = Collections.emptyList();
                }
            } else if (dpm.isUninstallBlocked(admin, app)) {
                return; // A pre-existing lock is not ours to undo.
            }
        } catch (RuntimeException unsupported) {
            return;
        }
        mark(step);
        try {
            if (control) {
                List<String> updated = new ArrayList<>(packages);
                updated.add(app);
                dpm.setUserControlDisabledPackages(admin, updated);
            } else {
                dpm.setUninstallBlocked(admin, app, true);
            }
        } catch (RuntimeException denied) {
            // Optional on some devices. Check for a partial write before dropping
            // the undo record. An unreadable result retains the record for recovery.
            try {
                if (control ? dpm.getUserControlDisabledPackages(admin).contains(app)
                        : dpm.isUninstallBlocked(admin, app)) return;
            } catch (RuntimeException unknown) {
                return;
            }
            unmark(step);
        }
    }

    private void restoreControl() {
        if (Build.VERSION.SDK_INT < 30) return;
        List<String> current = dpm.getUserControlDisabledPackages(admin);
        if (!current.contains(app)) return;
        if (Build.VERSION.SDK_INT >= 34) {
            // The only request we can have made on these releases is [our package].
            // Clearing that request leaves policies from other administrators intact.
            dpm.setUserControlDisabledPackages(admin, Collections.emptyList());
        } else {
            List<String> remaining = new ArrayList<>(current);
            remaining.remove(app);
            dpm.setUserControlDisabledPackages(admin, remaining);
        }
        require(!dpm.getUserControlDisabledPackages(admin).contains(app),
                I18n.t("تعذّر السماح بإيقاف سِتر ومسح بياناته. راجع قيود إدارة الجهاز."));
    }

    private void restrict(String key) {
        require(!users.hasUserRestriction(key) && !dpm.getUserRestrictions(admin).getBoolean(key),
                I18n.t("هذا الإعداد مقفل مسبقًا. لن يغيّر سِتر القيد الحالي."));
        mark(key);
        dpm.addUserRestriction(admin, key);
    }

    private void begin() {
        require(!isManaged(), I18n.t("ارفع قيود سِتر السابقة برمزك قبل إعادة التفعيل."));
        require(!journal.contains(PREVIOUS_HOST), I18n.t("راجع إدارة سِتر لإكمال استعادة إعدادات الشبكة."));
        for (String step : new String[] {DNS, RESTORE_AUTO, RESTORE_STRICT, FROM_DISABLED, VPN, ALWAYS_ON,
                APP_CONTROL, UNINSTALL, PREPARED, IN_PROGRESS}) {
            require(!journal.getBoolean(step, false), I18n.t("لم تكتمل العملية السابقة. راجع إدارة الجهاز قبل المتابعة."));
        }
        require(journal.edit().putBoolean(MANAGED, true).putBoolean(DNS_ONLY, true)
                        .remove(MAXIMUM).putBoolean(FAMILY,true)
                        .putBoolean(IN_PROGRESS, true).commit(), I18n.t("تعذّر حفظ تغييرات إدارة الجهاز. أعد المحاولة."));
    }

    /** Adopt an already effective lock after separate approval, without rewriting the provider. */
    public void adoptDnsOnly() throws Exception {
        synchronized (MUTEX) {
            preflight();
            require(canAdoptDns(), I18n.t("لم يعثر سِتر على قيد DNS سابق يطابق إعدادات الحجب."));
            verifyFilter();
            begin();
            try {
                protectSelf(APP_CONTROL);
                protectSelf(UNINSTALL);
                require(isDnsLocked(), I18n.t("تغيّر قفل إعدادات DNS. راجع الإعدادات قبل المتابعة."));
                require(appLocksMatch(), I18n.t("لم يؤكّد أندرويد حماية التطبيق."));
                verifyFilter();
                // Until this single commit succeeds, recovery can undo only new app locks.
                // There is no RESTORE_AUTO entry because the pre-transfer host is unknown.
                if (!journal.edit().putBoolean(DNS, true).remove(IN_PROGRESS).commit()) {
                    // A failed SharedPreferences commit may still update in-memory values.
                    journal.edit().remove(DNS).putBoolean(IN_PROGRESS, true).apply();
                    throw new IllegalStateException(I18n.t("تعذّر حفظ إعدادات قفل DNS السابق."));
                }
            } catch (Exception failure) {
                rollback(failure);
            }
        }
    }

    /** Separately authenticated release of this administrator's unadopted DNS lock only. */
    public void removeInheritedDnsRestriction() throws Exception {
        synchronized (MUTEX) {
            preflight();
            require(hasInheritedDnsRestriction(), I18n.t("لم يعثر سِتر على قيد DNS سابق يمكنه رفعه."));
            dpm.clearUserRestriction(admin, DNS);
            require(!dpm.getUserRestrictions(admin).getBoolean(DNS), I18n.t("تعذّر رفع قيد DNS السابق. راجع إدارة الجهاز."));
        }
    }

    /** Existing callers only consented to automatic mode or our already selected provider. */
    public void enableDnsOnly() throws Exception {
        DnsPlan plan = dnsPlan();
        require(plan.mode == DnsSetup.AUTOMATIC || plan.mode == DnsSetup.SITR_HOST,
                I18n.t("أعد التفعيل ووافق على إعداد خادم الحجب."));
        enableDnsOnly(plan, false);
    }

    private void releaseLegacyTunnel() throws Exception {
        String selected = dpm.getAlwaysOnVpnPackage(admin);
        if (app.equals(selected)) {
            // Only removal is supported. Never install a VPN or take over another provider.
            dpm.setAlwaysOnVpnPackage(admin, null, false);
            selected = dpm.getAlwaysOnVpnPackage(admin);
        }
        require(!app.equals(selected) && (selected != null || !dpm.isAlwaysOnVpnLockdownEnabled(admin)),
                I18n.t("لم يؤكّد أندرويد رفع قفل الاتصال السابق. أعد المحاولة برمزك."));
    }

    private void clearOwnedRestriction(String key) {
        if (!journal.getBoolean(key, false)) return;
        if (dpm.getUserRestrictions(admin).getBoolean(key)) dpm.clearUserRestriction(admin, key);
        require(!dpm.getUserRestrictions(admin).getBoolean(key), I18n.t("تعذّر رفع القيد السابق. أعد المحاولة برمزك."));
        unmark(key);
    }

    private void convertLegacy(boolean keepDnsLock) throws Exception {
        // Persist the transition before any write. A failure only unwinds Sitr's
        // recorded settings; it must never restore the old always-on lockdown.
        mark(IN_PROGRESS);
        if (journal.getBoolean(ALWAYS_ON, false) || app.equals(dpm.getAlwaysOnVpnPackage(admin))) {
            if (!journal.getBoolean(ALWAYS_ON, false)) mark(ALWAYS_ON);
            releaseLegacyTunnel();
            unmark(ALWAYS_ON);
        }
        clearOwnedRestriction(VPN);
        if (!keepDnsLock) clearOwnedRestriction(DNS);
        require(journal.edit().putBoolean(DNS_ONLY, true).remove(MAXIMUM).remove(PREPARED).commit(),
                I18n.t("تعذّر تسجيل الانتقال إلى حماية DNS."));
        for (int i=0; i<30 && (onVpn() || networks.getActiveNetwork()==null); i++) Thread.sleep(100);
    }

    private boolean prepareFilterChange(DnsPlan plan) {
        require(plan.matches(dnsPlan()), I18n.t("تغيّر إعداد الاتصال أثناء التفعيل. أعد المحاولة."));
        if (!plan.needsChange()) return false;
        // Upgrading a Sitr-controlled resolver must not replace the original
        // recovery target. Rollback still uses the exact host from the approved plan.
        if (plan.isPreviousFilter() && (journal.getBoolean(RESTORE_AUTO,false)
                || journal.getBoolean(RESTORE_STRICT,false))) return true;
        if (plan.hasProvider()) {
            require(journal.edit().putString(PREVIOUS_HOST, plan.host).putBoolean(RESTORE_STRICT,true)
                    .remove(RESTORE_AUTO).commit(), I18n.t("تعذّر حفظ إعداد الاتصال السابق."));
        } else if (!journal.getBoolean(RESTORE_STRICT,false)) {
            // OFF has no official setter. Release to automatic and never invent an OFF result.
            if (plan.mode==DnsSetup.OFF || plan.mode==DnsSetup.UNSET) mark(FROM_DISABLED);
            mark(RESTORE_AUTO);
        }
        return true;
    }

    private void applyFilter() {
        require(dpm.setGlobalPrivateDnsModeSpecifiedHost(admin,HOST)
                        == DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR,
                I18n.t("تعذّر الاتصال بخادم الحجب المشفّر. قد تمنعه هذه الشبكة. جرّب شبكة أخرى."));
        require(strict(), I18n.t("لم يؤكّد أندرويد إعداد خادم الحجب. لم نفعّل القفل."));
    }

    private void verifyFilter() {
        Network path = networks.getActiveNetwork();
        require(path != null && !onVpn() && probe.verify(path) && java.util.Objects.equals(path, networks.getActiveNetwork())
                        && !onVpn() && strict(),
                I18n.t("لم ينجح فحص التصفّح والحجب معًا. تحقّق من الشبكة وأعد المحاولة."));
    }

    private void verifyAndLock() throws Exception {
        verifyFilter();
        if (!restricted(DNS)) restrict(DNS);
        protectSelf(APP_CONTROL);
        protectSelf(UNINSTALL);
        for (int i=0; i<8 && !appLocksMatch(); i++) Thread.sleep(125);
        require(policyMatches(), I18n.t("لم يؤكّد أندرويد قفل DNS وحماية التطبيق."));
        verifyFilter();
        require(policyMatches(), I18n.t("تغيّرت إعدادات الجهاز أثناء الفحص. أعد المحاولة."));
        finishFamilySetup();
    }

    private void finishFamilySetup() {
        require(journal.edit().putBoolean(FAMILY,true).remove(IN_PROGRESS).commit(),
                I18n.t("تعذّر تسجيل اكتمال إعداد الفلتر العائلي. أعد المحاولة."));
    }

    /** Single activation path for a fresh owner and a PIN-approved migration. */
    void enableDnsOnly(DnsPlan approved, boolean migrate) throws Exception {
        synchronized (MUTEX) {
            preflight();
            require(migrate ? isLegacyVpn() : !isManaged(), I18n.t("تغيّرت حالة الإدارة. أعد التفعيل من سِتر."));
            require(approved != null && approved.matches(dnsPlan()), I18n.t("تغيّرت إعدادات الاتصال. أعد التفعيل."));
            if (!migrate) {
                require(!onVpn(), I18n.t("أوقف اتصال VPN الخارجي مؤقتًا لاختبار شبكة الهاتف العادية."));
                begin();
            }
            try {
                if (migrate) convertLegacy(false);
                require(!users.hasUserRestriction(DNS) && !dpm.getUserRestrictions(admin).getBoolean(DNS),
                        I18n.t("إعدادات DNS مقيّدة مسبقًا. راجع إدارة الجهاز."));
                require(!onVpn(), I18n.t("توجد شبكة VPN أخرى. لم نغيّر إعداداتها."));
                if (prepareFilterChange(approved)) applyFilter();
                verifyAndLock();
            } catch (Exception failure) {
                rollback(failure);
            }
        }
    }

    /**
     * Local PIN confirmation is required by the caller. Repair is distinct from
     * first activation: never tear down a working policy to create it again.
     */
    void rebuildDnsOnly(DnsPlan approved) throws Exception {
        synchronized (MUTEX) {
            preflight();
            require(!isCompatibility(), I18n.t("أعد فحص الاتصال الاحتياطي من شاشة سِتر."));
            require(isManaged(), I18n.t("لم تعد هناك إعدادات سابقة لسِتر. راجع إدارة الجهاز."));
            require(approved != null && approved.matches(dnsPlan()),
                    I18n.t("تغيّرت إعدادات الاتصال. أعد تأكيد إعادة البناء."));
            String selected = dpm.getAlwaysOnVpnPackage(admin);
            require(app.equals(selected) || (selected == null && !onVpn()
                            && !dpm.isAlwaysOnVpnLockdownEnabled(admin)),
                    I18n.t("يوجد اتصال VPN آخر أو قفل غير مؤكّد. راجع اتصالك ثم أعد المحاولة."));
            boolean hadLock = dpm.getUserRestrictions(admin).getBoolean(DNS);
            require(hadLock ? journal.getBoolean(DNS, false) : !users.hasUserRestriction(DNS),
                    I18n.t("يوجد قيد DNS سابق لا يديره سِتر. راجع إدارة الجهاز."));
            // A different custom host may have been chosen outside this journal.
            // Never overwrite it or replace the original provider saved for release.
            require(approved.mode != DnsSetup.OTHER_HOST || (journal.getBoolean(RESTORE_STRICT, false)
                            && approved.host.equalsIgnoreCase(journal.getString(PREVIOUS_HOST, null))),
                    I18n.t("تغيّر خادم DNS خارج سِتر. راجع إدارة الجهاز قبل إعادة التفعيل."));
            if (policyMatches()) {
                verifyFilter();
                require(policyMatches(), I18n.t("تغيّرت إعدادات الجهاز أثناء الفحص. أعد المحاولة."));
                if (journal.getBoolean(IN_PROGRESS,false) || !journal.getBoolean(FAMILY,false)) finishFamilySetup();
                return;
            }
            if (isLegacyVpn()) convertLegacy(true);
            else mark(IN_PROGRESS);
            require(networks.getActiveNetwork() != null && !onVpn()
                            && dpm.getAlwaysOnVpnPackage(admin) == null
                            && !dpm.isAlwaysOnVpnLockdownEnabled(admin),
                    I18n.t("تأكّد من اتصال الهاتف بشبكة عادية ثم أعد بناء الحماية."));
            require(hadLock == dpm.getUserRestrictions(admin).getBoolean(DNS)
                            && (hadLock || !users.hasUserRestriction(DNS)),
                    I18n.t("تغيّر قيد DNS أثناء إعادة البناء. راجع إدارة الجهاز."));
            boolean changingProvider = false;
            try {
                // Android can throw or return an error after applying a write.
                changingProvider = prepareFilterChange(approved);
                if (changingProvider) applyFilter();
                verifyAndLock();
            } catch (Exception failure) {
                // Leave all pre-existing locks and the recovery journal intact.
                // Restore only this attempt's DNS change, never the former VPN.
                if (changingProvider) {
                    try {
                        if (!hadLock) clearOwnedRestriction(DNS);
                        if (strict()) {
                            if (approved.hasProvider()) restoreHost(approved.host);
                            else restoreAutomatic();
                        }
                    } catch (Exception recovery) {
                        failure.addSuppressed(recovery);
                        throw new IllegalStateException(I18n.t("لم تكتمل استعادة الاتصال. راجع إدارة الجهاز ثم أعد المحاولة برمزك."), failure);
                    }
                }
                throw failure;
            }
        }
    }

    private void rollback(Exception failure) throws Exception {
        try {
            undo();
        } catch (Exception rollback) {
            failure.addSuppressed(rollback);
            throw new IllegalStateException(I18n.t("لم يكتمل التفعيل وقد تبقى بعض القيود. افتح «مراجعة إدارة الجهاز» واختر «رفع قيود سِتر بالرمز»."), failure);
        }
        throw failure;
    }

    public void disable() throws Exception {
        synchronized (MUTEX) {
            if (!isManaged()) return;
            preflight();
            undo();
        }
    }

    // Try every undo even if one fails. Never replace a different VPN or private DNS host.
    private void undo() throws Exception {
        require(journal.edit().putBoolean(IN_PROGRESS, true).remove(PREPARED).commit(),
                I18n.t("تعذّر حفظ طلب رفع القيود. أعد المحاولة."));
        Exception problem = null;
        try { SearchPolicy.disable(context); }
        catch(RuntimeException failure) { problem=failure; }
        if (isCompatibility() && journal.getBoolean(ALWAYS_ON,false)) {
            releaseLegacyTunnel();
            unmark(ALWAYS_ON);
            DnsVpnService.stopApproved();
        }
        for (String step : new String[] {ALWAYS_ON, VPN, DNS, RESTORE_STRICT, RESTORE_AUTO,
                APP_CONTROL, UNINSTALL}) {
            if (!journal.getBoolean(step, false)) continue;
            try {
                if (VPN.equals(step) || DNS.equals(step)) {
                    dpm.clearUserRestriction(admin, step);
                    require(!dpm.getUserRestrictions(admin).getBoolean(step), I18n.t("تعذّر رفع القيد عن إعدادات الشبكة. أعد المحاولة."));
                } else if (ALWAYS_ON.equals(step)) {
                    releaseLegacyTunnel();
                } else if (RESTORE_STRICT.equals(step)) {
                    restoreProvider();
                } else if (RESTORE_AUTO.equals(step) && (strict() || dnsPlan().isPreviousFilter())) {
                    restoreAutomatic();
                } else if (APP_CONTROL.equals(step)) {
                    restoreControl();
                } else if (UNINSTALL.equals(step) && dpm.isUninstallBlocked(admin, app)) {
                    dpm.setUninstallBlocked(admin, app, false);
                    require(!dpm.isUninstallBlocked(admin, app), I18n.t("تعذّر السماح بإزالة سِتر. راجع قيود إدارة الجهاز."));
                }
                unmark(step);
            } catch (Exception error) {
                if (problem == null) problem = error;
                else problem.addSuppressed(error);
            }
        }
        if (problem != null) throw problem;
        require(journal.edit().remove(MANAGED).remove(IN_PROGRESS).remove(DNS_ONLY).remove(MAXIMUM).remove(COMPATIBLE).remove(MULTIPLE)
                        .remove(FROM_DISABLED).remove(FAMILY).commit(),
                I18n.t("تعذّر حفظ نتيجة رفع القيود. أعد المحاولة."));
    }

    private void restoreAutomatic() {
        require(dpm.setGlobalPrivateDnsModeOpportunistic(admin)
                        == DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR && automatic(),
                I18n.t("تعذّرت إعادة DNS الخاص إلى وضع «تلقائي». أعد المحاولة."));
    }

    private void restoreProvider() throws Exception {
        String saved = journal.getString(PREVIOUS_HOST, null);
        String retry = I18n.t("تعذّرت استعادة خادم الشبكة السابق. تأكّد من اتصالك بالإنترنت وأعد المحاولة.");
        require(!journal.getBoolean(ALWAYS_ON, false) && !journal.getBoolean(DNS, false), retry);
        DnsPlan current = dnsPlan();
        require(current.mode != DnsSetup.UNAVAILABLE && current.mode != DnsSetup.UNSET, retry);
        if (current.mode != DnsSetup.AUTOMATIC && current.mode != DnsSetup.SITR_HOST
                && !current.isPreviousFilter()) return;
        require(current.matches(dnsPlan()), retry);
        // Some old tunnel journals did not retain a hostname. Never invent one.
        if (saved == null || saved.isEmpty()) {
            if (current.mode == DnsSetup.SITR_HOST) restoreAutomatic();
            return;
        }
        if (saved.equalsIgnoreCase(current.host)) return;
        restoreHost(saved);
    }

    private void restoreHost(String saved) {
        String retry = I18n.t("تعذّرت استعادة خادم الشبكة السابق. تأكّد من اتصالك بالإنترنت وأعد المحاولة.");
        boolean restored = false;
        try {
            restored = dpm.setGlobalPrivateDnsModeSpecifiedHost(admin, saved)
                    == DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR
                    && dpm.getGlobalPrivateDnsMode(admin) == DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME
                    && saved.equalsIgnoreCase(dpm.getGlobalPrivateDnsHost(admin));
        } finally {
            // If the previous custom server is unreachable, remove our potentially
            // unreachable provider and keep the journal so the owner can retry.
            if (!restored && (strict() || dnsPlan().isPreviousFilter()) && !HOST.equalsIgnoreCase(saved)) {
                restoreAutomatic();
            }
        }
        require(restored, retry);
    }

    /** Explicit test-device release only. No reset, data erasure or forced re-enrollment. */
    @SuppressWarnings("deprecation")
    public void releaseOwner() throws Exception {
        synchronized (MUTEX) {
            preflight();
            if (isManaged()) undo();
            else SearchPolicy.disable(context);
            require(!dpm.getUserRestrictions(admin).getBoolean(DNS),
                    I18n.t("راجع قيد DNS السابق وارفعه برمزك في خطوة منفصلة قبل إنهاء إدارة سِتر."));
            dpm.clearDeviceOwnerApp(app);
            require(!dpm.isDeviceOwnerApp(app), I18n.t("لم يسمح أندرويد بإنهاء إدارة سِتر. ما زال سِتر مالك الجهاز."));
        }
    }
}
