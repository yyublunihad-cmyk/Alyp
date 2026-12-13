# Alyp for Android

The Android app currently provides the platform foundation for a native port:

- user-approved screen capture through `MediaProjection`;
- touch taps and swipes through an explicitly enabled Accessibility Service;
- a live screen preview in the app;
- ONNX Runtime inference for entity, objective, and terrain models.

The Alyp game-reading and decision engine is not yet ported. The existing
Python/C++ engine, Electron interface, and desktop ADB session orchestration
remain desktop-only. The Android app can preview captured frames and run a
single detector analysis on demand, but it does not yet use terrain results for
navigation, combat strategy, or automatic touch control.

Build the APK from this directory with Android SDK 35 and Gradle 8.9 or later:

```sh
gradle assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
