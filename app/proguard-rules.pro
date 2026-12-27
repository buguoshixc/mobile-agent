# ==============================================================================
# ProGuard / R8 Rules for Mobile Agent (:app)
# ==============================================================================
# Note: Library-specific keep rules are supplied via consumerProguardFiles in
# :core:data (Room) and :automation (Shizuku AIDL / UserService / Accessibility).

# Preserve annotations, generics signatures, inner classes, and stack trace info
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, SourceFile, LineNumberTable
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations, AnnotationDefault

# Honor @Keep annotations across app & library modules
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
}

# ------------------------------------------------------------------------------
# kotlinx.serialization
# ------------------------------------------------------------------------------
-dontnote kotlinx.serialization.AnnotationsKt

# Keep `Companion` object fields of serializable classes
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}

# Keep `serializer()` on companion objects of serializable classes
-if @kotlinx.serialization.Serializable class ** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep `INSTANCE.serializer()` of serializable objects
-if @kotlinx.serialization.Serializable class ** {
    public static ** INSTANCE;
}
-keepclassmembers class <1> {
    public static <1> INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}

# Explicitly preserve Mobile Agent serializable models and generated serializers
-keep @kotlinx.serialization.Serializable class com.mobileagent.** { *; }
-keep,includedescriptorclasses class com.mobileagent.**$$serializer { *; }
-keepclassmembers class com.mobileagent.** {
    *** Companion;
}
-keepclasseswithmembers class com.mobileagent.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-dontwarn kotlinx.serialization.**

# ------------------------------------------------------------------------------
# Ktor Client & Embedded Ktor Server (CIO), OkHttp, Okio & Coroutines
# ------------------------------------------------------------------------------
-keep class io.ktor.client.engine.okhttp.OkHttpEngineContainer { *; }
-keep class * implements io.ktor.client.HttpClientEngineContainer { *; }
-keep class * implements io.ktor.client.HttpClientEngineFactory { *; }
-keep class io.ktor.server.cio.CIO { *; }
-keep class io.ktor.server.cio.CIOApplicationEngine** { *; }
-keep class * implements io.ktor.server.config.ConfigLoader {
    <init>();
}
-keep class io.ktor.server.config.HoconConfigLoader {
    <init>();
}
-keep class * implements kotlinx.coroutines.CoroutineExceptionHandler { *; }
-keep class * implements kotlinx.coroutines.internal.MainDispatcherFactory { *; }

-dontwarn io.ktor.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.slf4j.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn java.lang.invoke.**
-dontwarn java.lang.management.**
-dontwarn sun.misc.**

# ------------------------------------------------------------------------------
# Room & Koin ViewModels
# ------------------------------------------------------------------------------
-dontwarn androidx.room.paging.**
-keep class * extends androidx.lifecycle.ViewModel {
    <init>(...);
}
-dontwarn org.koin.**

# ------------------------------------------------------------------------------
# Android Components & Reflective Types
# ------------------------------------------------------------------------------
# Jetpack Compose ships its own consumer ProGuard rules; avoid blanket keeps.
-keep class com.mobileagent.app.service.AgentForegroundService { *; }

-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}
-keepclassmembers enum com.mobileagent.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
