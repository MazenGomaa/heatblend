# Release build (F7 finding 1): shrink and optimise, but keep every name.
# Names reach the log and saved files (tool kinds through ::class.simpleName, settings through enum names, exception
# class names in error lines), so nothing is renamed.
-dontobfuscate

# Classes whose methods the native library (libheatblend.so) finds by name.
-keep class io.github.mazengomaa.heatblend.NativeLib { *; }
-keep class io.github.mazengomaa.heatblend.usb.NativeUsbJni { *; }
-keep class io.github.mazengomaa.heatblend.blend.NativeYuv { *; }
-keepclasseswithmembernames class * { native <methods>; }
