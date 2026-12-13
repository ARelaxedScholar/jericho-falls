# Keep UniFFI / JNA native bridge classes intact under R8 shrinking.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class com.jerichofalls.core.** { *; }

# JNA's desktop AWT helpers reference java.awt.* which is absent on Android.
-dontwarn java.awt.**
