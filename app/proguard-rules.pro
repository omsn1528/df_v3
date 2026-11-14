# Keep only Android manifest entry points so R8 can shrink and optimize release builds.
-keep class app.viday.MainActivity { *; }
-keep class app.viday.WidgetConfigActivity { *; }
-keep class app.viday.AlarmReceiver { *; }
-keep class app.viday.BootReceiver { *; }
-keep class app.viday.WidgetRefreshJobService { *; }
-keep class app.viday.DashboardWidgetProvider { *; }
-keep class app.viday.CompactWidgetProvider { *; }
-keep class app.viday.DailyStatsWidgetProvider { *; }
