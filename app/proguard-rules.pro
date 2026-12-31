# Keep UniFFI / JNA bindings
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class uniffi.zincdrop_core.** { *; }

# JNA references desktop AWT classes that do not exist on Android.
-dontwarn java.awt.**
