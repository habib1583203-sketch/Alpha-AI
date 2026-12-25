# Alpha AI R8 / ProGuard Configuration
# Consumer ProGuard rules from Jetpack, Room, Firebase, OkHttp, Coil, and ML Kit are
# automatically merged by AGP. These rules protect app-specific reflection and metadata.

# Keep line numbers for crash stack trace diagnostics without exposing original source paths
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Preserve annotations used by Room, Firestore, and Firebase runtime reflection
-keepattributes *Annotation*,Signature,EnclosingMethod,InnerClasses

# Keep BuildConfig flags/fields referenced at runtime
-keep class com.aistudio.alphaai.phrone.BuildConfig { *; }

# Keep @Keep annotated classes and members (e.g., FirestoreMemoryDoc)
-keep,allowobfuscation @interface androidx.annotation.Keep
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
}

# Explicit keep for Firestore reflection-mapped document models
-keep class com.example.data.remote.FirestoreMemoryDoc { *; }

# Keep Room database schema, entities, and generated implementations
-keep class com.example.data.local.AlphaDatabase { *; }
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class com.example.data.local.** { *; }

# OkHttp optional TLS providers not present on Android runtime
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Coroutines & Kotlin metadata
-dontwarn kotlinx.coroutines.debug.**
-dontwarn java.lang.invoke.StringConcatFactory

# Credential Manager / Google ID reflection safety
-keep class androidx.credentials.** { *; }
-dontwarn androidx.credentials.**
-keep class com.google.android.libraries.identity.googleid.** { *; }

# Bundled ML Kit barcode scanning runtime reflection safety
-keep class com.google.mlkit.vision.barcode.internal.** { *; }
-dontwarn com.google.mlkit.**

# Firebase App Check production provider (reCAPTCHA Enterprise)
-keep class com.google.firebase.appcheck.recaptcha.** { *; }
