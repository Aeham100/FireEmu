# FireEmu keeps the JNI entry points of the native core and the enums that
# are serialised into sidecar JSON files.
-keep class com.fireemu.core.emu.NativeCore { *; }
-keep class com.fireemu.core.emu.JniBackend { *; }
-keep enum com.fireemu.core.** { *; }
-keepattributes Signature
