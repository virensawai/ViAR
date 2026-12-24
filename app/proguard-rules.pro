# Keep readable crash stack traces without leaking local source paths.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Keep ARCore native & reflection entry points.
-keep class com.google.ar.core.** { *; }
-dontwarn com.google.ar.core.**

# Keep bundled ML Kit Barcode Scanning & Barhopper JNI entry points.
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.libraries.barhopper.** { *; }
-keep class com.google.photos.vision.barhopper.** { *; }
-keepclassmembers class * {
    @com.google.android.gms.common.annotation.KeepName *;
}
-keepnames @com.google.android.gms.common.annotation.KeepName class *

# Strip verbose debug/trace logging from release builds while keeping warnings & errors.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
