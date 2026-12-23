-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keep,includedescriptorclasses class com.animefire.km.**$$serializer { *; }
-keepclassmembers class com.animefire.km.** { *** Companion; }
-keepclasseswithmembers class com.animefire.km.** { kotlinx.serialization.KSerializer serializer(...); }

# --- Hardening ---
-repackageclasses 'a'
-allowaccessmodification
-optimizationpasses 5
-renamesourcefileattribute ''
-keepattributes *Annotation*,InnerClasses,Signature
# Strip debug logging from release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}
-assumenosideeffects class kotlin.io.ConsoleKt {
    public static void println(...);
}

# Chromecast: the options provider is referenced only from the manifest meta-data
-keep class com.animefire.km.cast.CastOptionsProvider { *; }

# Keep all library code (bigger APK, fewer R8 surprises). Remove this line to shrink the APK again.
-dontshrink

-dontwarn org.jspecify.annotations.**

# Start.io
-keep class com.startapp.** { *; }
-keep class com.truenet.** { *; }
-keepattributes Exceptions,InnerClasses,Signature,Deprecated,SourceFile,LineNumberTable,*Annotation*,EnclosingMethod
-dontwarn android.webkit.JavascriptInterface
-dontwarn com.startapp.**
-dontwarn org.jetbrains.annotations.**
