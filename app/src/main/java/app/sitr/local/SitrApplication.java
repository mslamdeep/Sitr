package app.sitr.local;

public final class SitrApplication extends android.app.Application {
    // A single check can be shared by the foreground screen and the optional watcher.
    RouteChecks checks;

    // This stamp controls the update reminder only. It cannot authorize a policy
    // write or stand in for a live network check. Replacing the APK restarts us.
    private long version;
    @Override public void onCreate() {
        super.onCreate();
        I18n.load(this,I18n.selected(this));
        try { version=getPackageManager().getPackageInfo(getPackageName(),0).getLongVersionCode(); }
        catch (android.content.pm.PackageManager.NameNotFoundException ignored) { version=-1; }
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        I18n.load(this,I18n.selected(this));
    }

    boolean reviewPending() {
        return version<=0 || getSharedPreferences("checks",MODE_PRIVATE)
                .getLong("verified_version",-1)!=version;
    }

    void reviewed(SetupStatus.Reading reading) {
        if(version>0 && reading.protectedNow() && reviewPending())
            getSharedPreferences("checks",MODE_PRIVATE).edit().putLong("verified_version",version).apply();
    }
}
