# Keep JNI classes
-keep class com.micfilter.app.AudioEngineJni { *; }

# Keep native method names
-keepclasseswithmembernames class * {
    native <methods>;
}
