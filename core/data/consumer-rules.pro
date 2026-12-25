# Consumer ProGuard rules for :core:data
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class com.mobileagent.core.data.local.** { *; }
