# Keep the beta inspectable. Strip debug calls that include the pairing peer identifier.
-dontobfuscate
-keep class app.sitr.local.** { *; }
-keep class org.conscrypt.** { *; }
# Conscrypt has legacy pre-Lollipop adapters. This variant requires API 34.
-dontwarn com.android.org.conscrypt.SSLParametersImpl
-dontwarn org.apache.harmony.xnet.provider.jsse.SSLParametersImpl
-keep class io.github.muntashirakon.crypto.** { *; }
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keepattributes Signature,Exceptions,InnerClasses,EnclosingMethod
-assumenosideeffects class android.util.Log {
    public static int d(java.lang.String,java.lang.String);
}
