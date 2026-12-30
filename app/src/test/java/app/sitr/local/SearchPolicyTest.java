package app.sitr.local;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.os.Process;
import android.net.Uri;

import org.json.JSONArray;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Robolectric;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;

import java.net.URLEncoder;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 36}, shadows = {SearchPolicyTest.ChromeDpm.class, SearchPolicyTest.Signer.class},
        instrumentedPackages = {"app.sitr.local.EnrollmentIdentity"})
public class SearchPolicyTest {
    private static final String CHROME = "com.android.chrome";
    private static final String BLOCK = "URLBlocklist";
    private static final String SAFE = "ForceGoogleSafeSearch";
    private Context app;
    private ChromeDpm dpm;

    @Implements(className = "app.sitr.local.EnrollmentIdentity", isInAndroidSdk = false)
    public static class Signer {
        static boolean trusted;
        @Implementation protected static boolean trustedSelf(Context c) { return trusted; }
    }

    @Implements(DevicePolicyManager.class)
    public static class ChromeDpm {
        Bundle value = new Bundle();
        Bundle brave = new Bundle(), edge = new Bundle();
        Bundle forPackage(String name) {
            if(name.equals("com.brave.browser"))return brave;
            if(name.equals("com.microsoft.emmx"))return edge;
            assertEquals(CHROME,name);
            return value;
        }
        boolean owner = true, ignore, failAfterWrite, interrupt;
        int writes;
        @Implementation protected boolean isAdminActive(ComponentName admin) { return true; }
        @Implementation protected boolean isDeviceOwnerApp(String name) { return owner; }
        @Implementation protected Bundle getApplicationRestrictions(ComponentName admin, String name) {
            assertEquals(AdminReceiver.class.getName(), admin.getClassName());
            return new Bundle(forPackage(name));
        }
        @Implementation protected void setApplicationRestrictions(ComponentName admin, String name, Bundle b) {
            writes++;
            if (ignore) return;
            Bundle target=forPackage(name);
            target.clear();target.putAll(b);
            if (interrupt) throw new SimulatedExit();
            if (failAfterWrite) {
                failAfterWrite = false;
                throw new SecurityException();
            }
        }
    }

    private static class SimulatedExit extends Error {}

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        dpm = Shadow.extract(app.getSystemService(DevicePolicyManager.class));
        Signer.trusted = true;
        assertTrue(app.getSharedPreferences("sitr_search_policy", Context.MODE_PRIVATE).edit().clear().commit());
        for(SearchPolicy.Browser browser:SearchPolicy.Browser.values()) {
            if(browser!=SearchPolicy.Browser.CHROME)
                assertTrue(app.getSharedPreferences("sitr_search_policy_"+browser.pkg,Context.MODE_PRIVATE).edit().clear().commit());
            PackageInfo info=new PackageInfo();
            info.packageName=browser.pkg;
            info.applicationInfo=new ApplicationInfo();
            info.applicationInfo.packageName=browser.pkg;
            info.applicationInfo.enabled=true;
            shadowOf(app.getPackageManager()).installPackage(info);
        }
        assertTrue(SearchPolicy.available(app));
    }

    private void change(boolean enable) throws Exception {
        change(enable,null);
    }

    private void change(boolean enable,SearchPolicy.Browser browser) throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            if(browser!=null) {
                if(enable)SearchPolicy.enable(app,browser);
                else SearchPolicy.disable(app,browser);
            }
            else if (enable) SearchPolicy.enable(app);
            else SearchPolicy.disable(app);
            return null;
        });
        new Thread(task, "search-policy-test").start();
        try {
            task.get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Error error) throw error;
            if (e.getCause() instanceof Exception cause) throw cause;
            throw e;
        }
    }

    private static Set<String> decode(String text) throws Exception {
        JSONArray array = new JSONArray(text);
        assertTrue(array.length() > 0 && array.length() <= 1000);
        Set<String> result = new HashSet<>();
        for (int i = 0; i < array.length(); i++) assertTrue(result.add(array.getString(i)));
        return result;
    }

    @Test public void exactEncodedValuesNeverInjectQueryOrWildcard() throws Exception {
        assertEquals("%D8%A3+%D8%A8", BrowserRules.encode("أ ب"));
        assertEquals("a%2Bb%26%23%2A", BrowserRules.encode("a+b&#*"));
    }

    @Test public void photoRoutesApplyToEverySiteButNotToEveryPage() throws Exception {
        change(true);
        Set<String> rules = decode(dpm.value.getString(BLOCK));
        assertEquals(new HashSet<>(BrowserRules.compile()), rules);
        for (String link : List.of("https://www.magnific.com/photos/sexy-hot-girls",
                "https://example.org/photos/sexy-hot-girls?ref=other", "https://another.example/images/nude-portraits",
                "https://example.org/tag/nudity", "https://example.com/search/hot%20girls")) {
            assertTrue(link, rules.stream().anyMatch(r -> r.startsWith("*/") &&
                    Uri.parse(link).getEncodedPath().startsWith(r.substring(1))));
        }
        for (String path : List.of("/photos/flowers", "/photos/hot-coffee", "/search/hotel",
                "/images/essex", "/tag/health", "/category/sex-education", "/search/porn-addiction-help")) {
            assertFalse(path, rules.stream().anyMatch(r -> r.startsWith("*/") && path.startsWith(r.substring(1))));
        }
        assertTrue(rules.containsAll(List.of("*?query=sexy+hot+girls","*?query=sexy%20hot%20girls",
                "*?search=nude", "*?q=lingerie", "*?q=%D8%B9%D8%B1%D9%8A")));
        for (String term : List.of("porno", "nude", "hot girls", "hot girl", "sexy hot girls",
                "hot women", "عري", "صور عارية")) {
            String form = "*?term=" + BrowserRules.encode(term);
            assertTrue(form, rules.contains(form));
            assertTrue(form, rules.contains(form.replace("+", "%20")));
        }
        for (String term : List.of("flowers", "hot coffee", "hot weather", "hotel", "porn addiction help")) {
            String form = "*?term=" + BrowserRules.encode(term);
            assertFalse(form, rules.contains(form));
            assertFalse(form, rules.contains(form.replace("+", "%20")));
        }
        assertFalse(rules.contains("*?term=hot*"));
    }

    @Test public void everyTermHasAnExactRuleOnEachEngineAndReleasePreservesPeers() throws Exception {
        dpm.value.putInt("OtherPolicy", 4);
        change(true);
        assertTrue(SearchPolicy.enabled(app));
        assertTrue(dpm.value.getBoolean(SAFE));
        Set<String> rules = decode(dpm.value.getString(BLOCK));
        {
            String prefix = "*?q=";
            for (String term : SearchTerms.phrases())
                assertTrue(rules.contains(prefix + URLEncoder.encode(term, "UTF-8")));
            for (String term : SearchTerms.exactOnly())
                assertTrue(rules.contains(prefix + URLEncoder.encode(term, "UTF-8")));
            for (String term : SearchTerms.photoQueries())
                assertTrue(rules.contains(prefix + BrowserRules.encode(term)));
            assertFalse(rules.contains(prefix + "porn+addiction"));
            assertTrue(rules.contains(prefix + "Porno"));
            assertTrue(rules.contains(prefix + "PORNO"));
            for(String term:List.of("hot","Hot","HOT"))
                assertTrue(prefix+term,rules.contains(prefix+term));
            assertFalse(rules.contains(prefix+"hot+chocolate"));
            assertFalse(rules.contains(prefix+"hot+weather"));
            assertFalse(rules.contains(prefix+"hot*"));
        }
        for (String rule : rules) {
            assertTrue(rule, rule.matches("\\*\\?[a-z]+=[a-zA-Z0-9%+_.-]+|\\*/[a-zA-Z0-9%_.-]+(?:/[a-zA-Z0-9%_.-]+)*/?")
                    || rule.equals("google.com?q="+SearchPolicy.CONTROL));
        }
        change(true);
        assertEquals(1, dpm.writes);
        dpm.value.putString("OtherNewPolicy", "keep");
        change(false);
        assertFalse(SearchPolicy.enabled(app));
        assertEquals(2, dpm.value.size());
        assertEquals(4, dpm.value.getInt("OtherPolicy"));
        assertEquals("keep", dpm.value.getString("OtherNewPolicy"));
        change(false);
        assertEquals(2, dpm.writes);
    }

    private SearchPolicy.Status inspect() throws Exception {
        FutureTask<SearchPolicy.Status> task=new FutureTask<>(()->SearchPolicy.inspect(app,SearchPolicy.Browser.CHROME));
        new Thread(task,"inspect-policy-test").start();
        return task.get(10,TimeUnit.SECONDS);
    }

    private String words(SetupStatus provider) throws Exception {
        FutureTask<String> task=new FutureTask<>(()->{
            ShadowBinder.setCallingUid(Process.SHELL_UID);
            provider.call("follow",null,null);
            try(var row=provider.query(Uri.parse("content://app.sitr.local.setup/v2/words"),null,null,null,null)) {
                assertTrue(row.moveToFirst());
                assertEquals(1,row.getColumnCount());
                return row.getString(0);
            } finally {
                provider.call("end",null,null);
            }
        });
        new Thread(task,"assistant-words-test").start();
        return task.get(10,TimeUnit.SECONDS);
    }

    @Test public void sameSizeSameFormatChangeStillOffersAnUpdateWithoutWriting() throws Exception {
        var provider=Robolectric.buildContentProvider(SetupStatus.class).create().get();
        assertEquals("off",words(provider));
        change(true,SearchPolicy.Browser.BRAVE);
        assertEquals("partial",words(provider));
        var journal=app.getSharedPreferences("sitr_search_policy_com.brave.browser",Context.MODE_PRIVATE);
        String current=dpm.brave.getString(BLOCK);
        String old=current.replace("*?q=hot+girl\"","google.com?q=old+rule\"");
        assertNotEquals(current,old);
        assertEquals(decode(current).size(),decode(old).size());
        dpm.brave.putString(BLOCK,old);
        assertTrue(journal.edit().putString("published_rules",old).commit());
        assertTrue(SearchPolicy.needsUpdate(app,SearchPolicy.Browser.BRAVE));
        assertEquals("update",words(provider));
        assertEquals(1,dpm.writes);
        assertEquals(old,journal.getString("published_rules",null));
        assertEquals(old,dpm.brave.getString(BLOCK));
        change(true,SearchPolicy.Browser.BRAVE);
        assertEquals(current,dpm.brave.getString(BLOCK));
        assertEquals("partial",words(provider));
        assertEquals(2,dpm.writes);
    }

    @Test public void assistantDistinguishesAvailableBrowsersFromSavedPolicies() throws Exception {
        var provider=Robolectric.buildContentProvider(SetupStatus.class).create().get();
        change(true,SearchPolicy.Browser.CHROME);
        change(true,SearchPolicy.Browser.BRAVE);
        assertEquals("partial",words(provider));
        change(true,SearchPolicy.Browser.EDGE);
        assertEquals("current",words(provider));
        change(false,SearchPolicy.Browser.EDGE);
        assertEquals("partial",words(provider));
        shadowOf(app.getPackageManager()).removePackage(SearchPolicy.Browser.EDGE.pkg);
        assertEquals("current",words(provider));
    }

    @Test public void anUnavailableBrowserDoesNotHideAnotherUpdateOrClaimForeignRules() throws Exception {
        var provider=Robolectric.buildContentProvider(SetupStatus.class).create().get();
        change(true);
        change(true,SearchPolicy.Browser.EDGE);
        shadowOf(app.getPackageManager()).removePackage(CHROME);
        assertEquals("missing",words(provider));
        var journal=app.getSharedPreferences("sitr_search_policy_com.microsoft.emmx",Context.MODE_PRIVATE);
        assertTrue(journal.edit().putInt("rules_format",3).commit());
        assertEquals("update",words(provider));
        dpm.edge.putString(BLOCK,"[\"unrelated.example\"]");
        assertEquals("missing",words(provider));
        change(false,SearchPolicy.Browser.CHROME);
        assertEquals("conflict",words(provider));
        assertEquals("[\"unrelated.example\"]",dpm.edge.getString(BLOCK));
        assertEquals(3,dpm.writes);
    }

    @Test public void liveStateDetectsRemovedRulesAndExplicitRepublishReallyWrites() throws Exception {
        assertEquals(SearchPolicy.Status.OFF,inspect());
        change(true);
        assertEquals(SearchPolicy.Status.CURRENT,inspect());
        FutureTask<Void> task=new FutureTask<>(()->{SearchPolicy.enable(app,SearchPolicy.Browser.CHROME,true);return null;});
        new Thread(task,"republish-policy-test").start();
        task.get(10,TimeUnit.SECONDS);
        assertEquals(2,dpm.writes);
        dpm.value.remove(BLOCK);
        assertEquals(SearchPolicy.Status.MISSING,inspect());
        change(true);
        assertEquals(SearchPolicy.Status.CURRENT,inspect());
        dpm.value.putString(BLOCK,"[\"other.example\"]");
        assertEquals(SearchPolicy.Status.CONFLICT,inspect());
        change(false);
        assertEquals("[\"other.example\"]",dpm.value.getString(BLOCK));
        dpm.owner=false;
        assertEquals(SearchPolicy.Status.UNKNOWN,inspect());
    }

    @Test public void foreignPoliciesAreNeverAdoptedOrErased() throws Exception {
        dpm.value.putString(BLOCK, "[\"existing.example\"]");
        assertThrows(IllegalStateException.class, () -> change(true));
        change(false);
        assertEquals(0, dpm.writes);
        dpm.value.remove(BLOCK);
        dpm.value.putBoolean(SAFE, false);
        change(true);
        assertFalse(dpm.value.getBoolean(SAFE));
        dpm.value.putString(BLOCK, "[\"changed.example\"]");
        change(false);
        assertTrue(dpm.value.containsKey(SAFE));
        assertEquals("[\"changed.example\"]", dpm.value.getString(BLOCK));
        assertEquals(1, dpm.writes);
    }

    @Test public void browsersUseSeparateJournalsAndGlobalReleaseCleansAll() throws Exception {
        dpm.brave.putInt("Other",7);
        change(true,SearchPolicy.Browser.BRAVE);
        assertTrue(dpm.value.isEmpty());
        assertTrue(dpm.edge.isEmpty());
        assertTrue(SearchPolicy.enabled(app,SearchPolicy.Browser.BRAVE));
        assertFalse(SearchPolicy.enabled(app,SearchPolicy.Browser.CHROME));
        var rules=decode(dpm.brave.getString(BLOCK));
        assertEquals(1000,rules.size());
        assertTrue(rules.contains("*?q=porno"));
        assertTrue(rules.contains("google.com?q="+SitrSearch.control().getQueryParameter("q")));
        assertTrue(rules.contains("*?query=porno"));
        change(true,SearchPolicy.Browser.EDGE);
        change(true);
        change(false,SearchPolicy.Browser.BRAVE);
        assertEquals(7,dpm.brave.getInt("Other"));
        assertFalse(dpm.brave.containsKey(BLOCK));
        assertTrue(dpm.value.containsKey(BLOCK) && dpm.edge.containsKey(BLOCK));
        change(false);
        assertTrue(dpm.edge.isEmpty() && dpm.value.isEmpty());
        assertFalse(SearchPolicy.enabled(app));
    }

    @Test public void upgrade091RequiresAnOwnedListForEachBrowser() throws Exception {
        // The last 22 optional entries in 0.9.1 were s/text/keyword searches.
        var released = new java.util.ArrayList<>(BrowserRules.compile().subList(0,977));
        for (String term : List.of("nudes","naked","nudity","sexy","nsfw","erotic","xxx"))
            for (String key : List.of("s","text","keyword")) released.add("*?"+key+"="+term);
        released.add("*?s=hot");
        released.add("google.com?q="+SearchPolicy.CONTROL);
        String old=new JSONArray(released).toString();
        assertEquals(1000,decode(old).size());
        for (var browser : SearchPolicy.Browser.values()) {
            String suffix=browser==SearchPolicy.Browser.CHROME ? "" : "_"+browser.pkg;
            var journal=app.getSharedPreferences("sitr_search_policy"+suffix,Context.MODE_PRIVATE);
            assertTrue(journal.edit().putBoolean("confirmed",true).putString("published_rules",old)
                    .putInt("rules_format",5).commit());
            Bundle live=dpm.forPackage(browser.pkg);
            live.putString(BLOCK,old);
            live.putString("other","keep");
            assertTrue(SearchPolicy.needsUpdate(app,browser));
            String foreign=old.replace("*?s=hot","*?s=foreign");
            live.putString(BLOCK,foreign);
            assertThrows(IllegalStateException.class,()->change(true,browser));
            assertEquals(foreign,live.getString(BLOCK));
            live.putString(BLOCK,old);
            change(true,browser);
            assertFalse(SearchPolicy.needsUpdate(app,browser));
            assertEquals(live.getString(BLOCK),journal.getString("published_rules",null));
            assertTrue(decode(live.getString(BLOCK)).containsAll(List.of("*?term=hot+girls","*?term=hot%20girls")));
            assertEquals("keep",live.getString("other"));
        }
        assertEquals(3,dpm.writes);
    }

    @Test public void previousPhotoPolicyUpgradesWithoutBlockingEntirePlatforms() throws Exception {
        String old=new JSONArray(List.of("google.com?q=hot","google.com?q=hot+girls","google.com?q=Sex")).toString();
        dpm.value.putString(BLOCK,old);
        assertTrue(app.getSharedPreferences("sitr_search_policy",Context.MODE_PRIVATE).edit()
                .putBoolean("confirmed",true).putString("published_rules",old).putInt("rules_format",3).commit());
        assertEquals(SearchPolicy.Status.UPDATE,inspect());
        assertEquals(0,dpm.writes);
        change(true);
        assertEquals(SearchPolicy.Status.CURRENT,inspect());
        Set<String> rules=decode(dpm.value.getString(BLOCK));
        assertEquals(1000,rules.size());
        for (String query : List.of("XXX","Sexy","SEXY","hot girl","Hot Girls","HOT GIRLS","hot girls photos",
                "lingerie photoshoot","women in lingerie","نساء بملابس داخلية","جلسات تصوير مثيرة","بنات بلباس داخلي"))
            assertTrue(query,rules.contains("*?q="+URLEncoder.encode(query,"UTF-8")));
        assertTrue(rules.containsAll(List.of("*?q=hot%20girls","*/s/photos/hot-girl",
                "*/search/hot%20girl")));
        for (String rule : List.of("unsplash.com","pexels.com","google.com?q=lingerie"))
            assertFalse(rules.contains(rule));
    }

    @Test public void upgrade072DoesNotTreatAnOldFilterAsCurrent() throws Exception {
        String old=new JSONArray(List.of("google.com?q=porno","google.com?q=hot+girls")).toString();
        dpm.value.putString(BLOCK,old);
        dpm.value.putString("other","keep");
        assertTrue(app.getSharedPreferences("sitr_search_policy",Context.MODE_PRIVATE).edit()
                .putBoolean("confirmed",true).putString("published_rules",old).putInt("rules_format",2).commit());
        assertEquals(SearchPolicy.Status.UPDATE,inspect());
        assertEquals(0,dpm.writes);
        change(true);
        assertEquals(SearchPolicy.Status.CURRENT,inspect());
        Set<String> rules=decode(dpm.value.getString(BLOCK));
        assertEquals(1000,rules.size());
        assertTrue(rules.containsAll(List.of("*?q=hot","*?q=hot+girls",
                "*?q=porno","*?q=HOT","*?q=Hot")));
        change(false);
        assertEquals("keep",dpm.value.getString("other"));
    }

    @Test public void upgrade070KeepsProtectionAndCanRecoverAfterInterruption() throws Exception {
        String old=new JSONArray(List.of("google.com/search?q=porno")).toString();
        dpm.value.putString(BLOCK,old);
        dpm.value.putBoolean(SAFE,true);
        dpm.value.putString("other","keep");
        assertTrue(app.getSharedPreferences("sitr_search_policy",Context.MODE_PRIVATE).edit()
                .putBoolean("confirmed",true).putString("published_rules",old).putBoolean("added_safe_search",true).commit());
        assertTrue(SearchPolicy.needsUpdate(app,SearchPolicy.Browser.CHROME));
        assertEquals(SearchPolicy.Status.UPDATE,inspect());
        dpm.ignore=true;
        assertThrows(IllegalStateException.class,()->change(true));
        assertEquals(old,dpm.value.getString(BLOCK));
        dpm.ignore=false;
        dpm.interrupt=true;
        assertThrows(SimulatedExit.class,()->change(true));
        assertTrue(SearchPolicy.needsUpdate(app,SearchPolicy.Browser.CHROME));
        dpm.interrupt=false;
        change(true);
        assertTrue(decode(dpm.value.getString(BLOCK)).contains("*?q=porno"));
        assertFalse(SearchPolicy.needsUpdate(app,SearchPolicy.Browser.CHROME));
        change(false);
        assertEquals(1,dpm.value.size());
        assertEquals("keep",dpm.value.getString("other"));
    }

    @Test public void unconfirmedOrFailedWriteCannotMasqueradeAsActive() throws Exception {
        dpm.ignore = true;
        assertThrows(IllegalStateException.class, () -> change(true));
        assertFalse(SearchPolicy.enabled(app));
        dpm.ignore = false;
        dpm.failAfterWrite = true;
        assertThrows(IllegalStateException.class, () -> change(true));
        assertTrue(dpm.value.isEmpty());
        assertFalse(SearchPolicy.enabled(app));
    }

    @Test public void interruptedApplyCanBeRetriedOrUndoneBeforeAcknowledgement() throws Exception {
        dpm.interrupt = true;
        assertThrows(SimulatedExit.class, () -> change(true));
        assertFalse(SearchPolicy.enabled(app));
        assertTrue(dpm.value.containsKey(BLOCK));
        dpm.interrupt = false;
        change(false);
        assertTrue(dpm.value.isEmpty());
        dpm.interrupt = true;
        assertThrows(SimulatedExit.class, () -> change(true));
        dpm.interrupt = false;
        change(true);
        assertTrue(SearchPolicy.enabled(app));
        dpm.ignore = true;
        assertThrows(IllegalStateException.class, () -> change(false));
        assertTrue(SearchPolicy.enabled(app));
        dpm.ignore = false;
        change(false);
        assertTrue(dpm.value.isEmpty());
    }

    @Test public void onlyTrustedOwnerWithChromeCanPublishAndUninstallCannotStrandRelease() throws Exception {
        assertThrows(IllegalStateException.class, () -> SearchPolicy.enable(app));
        dpm.owner = false;
        assertThrows(IllegalStateException.class, () -> change(true));
        dpm.owner = true;
        Signer.trusted = false;
        assertThrows(IllegalStateException.class, () -> change(true));
        assertEquals(0, dpm.writes);
        Signer.trusted = true;
        change(true);
        shadowOf(app.getPackageManager()).removePackage(CHROME);
        assertFalse(SearchPolicy.available(app));
        change(false);
        assertTrue(dpm.value.isEmpty());
        assertThrows(IllegalStateException.class, () -> change(true));
    }
}
