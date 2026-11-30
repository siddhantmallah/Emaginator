# Compose, CameraX and coroutines ship their own consumer rules.
-dontwarn org.jetbrains.annotations.**

# ML Kit looks its detectors up through a component registry by class. With R8 full mode the
# vision-common internals were optimised so the lookup returned null and image labelling crashed on
# every frame (release builds only). Keep ML Kit's classes as they ship.
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_common.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_label.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_label_bundled.** { *; }
