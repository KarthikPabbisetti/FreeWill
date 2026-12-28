# Baseline ProGuard / R8 keep rules for Freewill (com.freewill.app / com.example.gemvault).
#
# NOTE: Release minification/shrinking is currently disabled in app/build.gradle.kts
# for v1.0 because AGP 9.4.1 / R8 9.4.24 with optimization.packageScope containing
# "kotlin.**" and "androidx.**" triggered a cross-package IllegalAccessError:
#   kotlin.text.StringsKt__StringNumberConversionsJVMKt (repackaged to default pkg `ba3`)
#   extending package-private kotlin.text.StringsKt__IndentKt (`kotlin.text.j`).
#
# Also note: AGP 9.4 automatically combines rules from app/src/main/keepRules/rules.keep.
# Keep this file in sync when re-enabling R8 in a future AGP/R8 release, and prefer
# testing the signed release APK on-device before shipping.

# --- Room (gemvault_focus.db) ---
-keep class * extends androidx.room.RoomDatabase {
    void <init>();
}
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep @androidx.room.Dao abstract class * { *; }
-keep class com.example.gemvault.data.local.**_Impl { *; }
-dontwarn androidx.room.paging.**

# --- WorkManager ---
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.example.gemvault.receiver.BootReconciliationWorker { *; }
-keep class com.example.gemvault.scheduler.ServiceHealthWorker { *; }
-keep class com.example.gemvault.scheduler.ScheduleSyncWorker { *; }
-keep class com.example.gemvault.data.usage.UsageRollupWorker { *; }

# --- AndroidX Startup ---
-keepnames class * extends androidx.startup.Initializer
-keep class * extends androidx.startup.Initializer {
    public <init>();
}

# --- Media3 ---
-keep class androidx.media3.session.MediaSessionService { *; }
-keep class * extends androidx.media3.session.MediaSessionService { *; }
-dontwarn androidx.media3.**

# --- Glance App Widgets ---
-keep class * extends androidx.glance.appwidget.GlanceAppWidget { *; }
-keep class * extends androidx.glance.appwidget.GlanceAppWidgetReceiver { *; }
-keep class com.example.gemvault.widget.FocusStreakWidget { *; }
-keep class com.example.gemvault.widget.FocusStreakWidgetReceiver { *; }
-keep class com.example.gemvault.widget.UsageSummaryWidget { *; }
-keep class com.example.gemvault.widget.UsageSummaryWidgetReceiver { *; }

# --- AndroidManifest Components ---
-keep class com.example.gemvault.MainActivity { *; }
-keep class com.example.gemvault.ShortsBlockerService { *; }
-keep class com.example.gemvault.service.FocusEngineService { *; }
-keep class com.example.gemvault.service.AmbientAudioService { *; }
-keep class com.example.gemvault.AppDeviceAdminReceiver { *; }
-keep class com.example.gemvault.receiver.BootPersistenceReceiver { *; }
-keep class com.example.gemvault.scheduler.ScheduleAlarmReceiver { *; }
-keep class com.example.gemvault.scheduler.ScheduleExactAlarmPermissionReceiver { *; }
