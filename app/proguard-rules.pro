# The legacy projection host loads SDK classes across the app/Android Auto
# classloader boundary. Keep this compatibility surface intact while shrinking
# the application and its AndroidX dependencies.
-keep class com.google.** { *; }
-keep class android.support.car.** { *; }
-keep class dev.autovideo.probe.CarService { *; }
-keep class dev.autovideo.probe.CarVideoActivity { *; }
