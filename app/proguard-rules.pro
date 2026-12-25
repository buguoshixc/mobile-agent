# ==============================================================================
# ProGuard / R8 Rules for Mobile Agent (:app)
# ==============================================================================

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
-keep class io.ktor.client.engine.okhttp.** { *; }
-keep class * implements io.ktor.client.HttpClientEngineContainer { *; }
-keep class * implements io.ktor.client.HttpClientEngineFactory { *; }
-keep class io.ktor.server.cio.** { *; }
-keep class io.ktor.server.engine.** { *; }
-keep class io.ktor.server.application.** { *; }
-keep class io.ktor.server.routing.** { *; }
-keep class io.ktor.network.** { *; }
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
# Room Database & Entities / DAOs
# ------------------------------------------------------------------------------
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class com.mobileagent.core.data.local.** { *; }
-dontwarn androidx.room.paging.**

# ------------------------------------------------------------------------------
# Koin DI & ViewModels
# ------------------------------------------------------------------------------
-keep class org.koin.** { *; }
-keepclassmembers class com.mobileagent.app.di.** { *; }
-keep class * extends androidx.lifecycle.ViewModel {
    <init>(...);
}
-dontwarn org.koin.**

# ------------------------------------------------------------------------------
# Shizuku AIDL, Remote Shell-UID UserService & VirtualDisplay Reflection
# ------------------------------------------------------------------------------
# Shizuku instantiates ShizukuAutomationUserService by exact class name in a
# separate shell-uid process using reflection on its constructors.
-keep class com.mobileagent.automation.shizuku.ShizukuAutomationUserService {
    <init>();
    <init>(android.content.Context);
    *;
}
-keep interface com.mobileagent.automation.shizuku.IShizukuAutomationService { *; }
-keep class com.mobileagent.automation.shizuku.IShizukuAutomationService$** { *; }
-keep class * extends com.mobileagent.automation.shizuku.IShizukuAutomationService$Stub { *; }
-keep class com.mobileagent.automation.VirtualDisplayCapableController { *; }
-keep class com.mobileagent.automation.VirtualDisplayAllocation { *; }
-keep class com.mobileagent.automation.VirtualDisplayCreateResult** { *; }
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**
-dontwarn android.app.ActivityThread

# ------------------------------------------------------------------------------
# Jetpack Compose, Android Components & Reflective Types
# ------------------------------------------------------------------------------
-keep class androidx.compose.runtime.** { *; }
-keepclassmembers class * {
    @androidx.compose.runtime.Composable *;
}
-keep class com.mobileagent.automation.accessibility.MobileAgentAccessibilityService { *; }
-keep class com.mobileagent.app.service.AgentForegroundService { *; }

-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}
-keepclassmembers enum com.mobileagent.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
