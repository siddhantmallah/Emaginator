# Compose, CameraX and coroutines ship their own consumer rules.
-dontwarn org.jetbrains.annotations.**

# ML Kit looks its detectors up through a component registry by class. With R8 full mode the
# vision-common internals were optimised so the lookup returned null and image labelling crashed on
# every frame (release builds only). Keep ML Kit's classes as they ship.
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_common.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_label.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_label_bundled.** { *; }

# MediaPipe (Portrait's live segmentation, gesture capture) registers its JNI methods by class and
# method name from native code. When R8 renamed those classes, registration aborted the whole app the
# moment the camera loaded the model ("Failed during native method registration ... re-obfuscated").
-keep class com.google.mediapipe.** { *; }
-keep class com.google.protobuf.** { *; }
# Any class with native methods keeps its name, and so do the classes used in their signatures.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
# Optional parts of MediaPipe this app never uses (an LLM backend and graph-profiling protos).
-dontwarn com.google.ai.edge.litertlm.**
-dontwarn com.google.mediapipe.proto.**

# Flogger (logging inside MediaPipe Tasks) finds its caller by class name on the stack; renamed, it
# throws "no caller found on the stack" and the segmenter / gesture model fail to start.
-keep class com.google.common.flogger.** { *; }
-dontwarn com.google.common.flogger.**
