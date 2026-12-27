# ==============================================================================
# Consumer ProGuard / R8 Rules for :automation
# ==============================================================================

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
-keep class com.mobileagent.automation.accessibility.MobileAgentAccessibilityService { *; }

-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**
-dontwarn android.app.ActivityThread
