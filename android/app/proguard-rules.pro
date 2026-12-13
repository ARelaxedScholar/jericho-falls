# Keep UniFFI / JNA native bridge classes intact under R8 shrinking.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class com.jerichofalls.core.** { *; }
