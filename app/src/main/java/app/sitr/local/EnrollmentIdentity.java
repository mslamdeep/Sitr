package app.sitr.local;

import android.app.admin.DeviceAdminInfo;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;
import java.security.MessageDigest;
import java.util.Locale;

/** Local preflight only. The outgoing DPC is responsible for its own target verification. */
final class EnrollmentIdentity {
    static final String SITR = "app.sitr.local";
    static final String TARGET = SITR + "/.AdminReceiver";
    static final String SIGNER = "05377d48040a5310cedb7809524579f13f014f27f2e0108d66fec574ce51de18";
    static final String ANDOFF = "app.plucky.dpc";
    static final String SOURCE = ANDOFF + "/.PluckyDAR";
    // Pinned to the verified APK distributed from https://up.pluckeye.net/andoff.apk,
    // version 2.14.19-PA. Other distribution channels/signers need independent review.
    static final String ANDOFF_SIGNER = "651c80a5c9b152f140089ae2373a701d27da9b2f29e0877817a4ea761c0fd9f8";

    enum Manager { SELF, PROFILE, ANDOFF_VERIFIED, ANDOFF_UNKNOWN, OTHER, NO_VISIBLE_OWNER, UNVERIFIED }
    private EnrollmentIdentity() {}

    static boolean matches(PackageInfo info, String expectedName, String expectedHash) {
        if (info == null || !expectedName.equals(info.packageName) || info.signingInfo == null) return false;
        Signature[] active = info.signingInfo.getApkContentsSigners();
        if (active == null || active.length != 1 || active[0] == null) return false;
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(active[0].toByteArray());
            StringBuilder hex = new StringBuilder(64);
            for (byte b : bytes) hex.append(String.format(Locale.ROOT,"%02x", b & 255));
            return expectedHash.contentEquals(hex);
        } catch (Exception invalid) { return false; }
    }

    @SuppressWarnings("deprecation")
    private static boolean verify(Context context, String component, String fingerprint, boolean target) {
        ComponentName name = ComponentName.unflattenFromString(component);
        if (name == null) return false;
        try {
            PackageManager pm = context.getPackageManager();
            PackageInfo apk = pm.getPackageInfo(name.getPackageName(),PackageManager.GET_SIGNING_CERTIFICATES);
            if (!matches(apk,name.getPackageName(),fingerprint)) return false;
            ActivityInfo receiver = pm.getReceiverInfo(name,PackageManager.GET_META_DATA);
            if (!name.getClassName().equals(receiver.name) || !name.getPackageName().equals(receiver.packageName)
                    || !receiver.enabled || !receiver.applicationInfo.enabled || !receiver.exported
                    || !android.Manifest.permission.BIND_DEVICE_ADMIN.equals(receiver.permission)) return false;
            if (!target) return true;
            ResolveInfo descriptor = new ResolveInfo();
            descriptor.activityInfo = receiver;
            DeviceAdminInfo admin = new DeviceAdminInfo(context,descriptor);
            return admin.supportsTransferOwnership() && name.equals(admin.getComponent());
        } catch (Exception invalid) { return false; }
    }

    static boolean trustedSelf(Context c) {
        return SITR.equals(c.getPackageName()) && verify(c,TARGET,SIGNER,true);
    }

    static boolean trustedAndoff(Context c) {
        DevicePolicyManager dpm = c.getSystemService(DevicePolicyManager.class);
        try {
            return dpm != null && dpm.isDeviceOwnerApp(ANDOFF)
                    && dpm.isAdminActive(ComponentName.unflattenFromString(SOURCE))
                    && verify(c,SOURCE,ANDOFF_SIGNER,false);
        } catch (RuntimeException unavailable) { return false; }
    }

    static Manager manager(Context c) {
        try {
            DevicePolicyManager dpm = c.getSystemService(DevicePolicyManager.class);
            if (dpm == null || !trustedSelf(c)) return Manager.UNVERIFIED;
            if (new Policy(c).isOwner()) return Manager.SELF;
            if (dpm.isProfileOwnerApp(SITR)) return Manager.PROFILE;
            if (dpm.isDeviceOwnerApp(ANDOFF))
                return trustedAndoff(c) ? Manager.ANDOFF_VERIFIED : Manager.ANDOFF_UNKNOWN;
            java.util.List<ComponentName> admins = dpm.getActiveAdmins();
            if (admins != null) for (ComponentName name : admins)
                if (dpm.isDeviceOwnerApp(name.getPackageName())) return Manager.OTHER;
            return Manager.NO_VISIBLE_OWNER;
        } catch (RuntimeException unavailable) { return Manager.UNVERIFIED; }
    }
}
