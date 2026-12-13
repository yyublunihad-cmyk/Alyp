# Alyp for Android

The Android app currently provides the platform foundation for a native port:

- user-approved screen capture through `MediaProjection`;
- touch taps and swipes through an explicitly enabled Accessibility Service;
- a live screen preview in the app;
- ONNX Runtime inference for entity, objective, and terrain models.

The Alyp game-reading and decision engine is not yet ported. The existing
Python/C++ engine, Electron interface, and desktop ADB session orchestration
remain desktop-only. The Android app can run a basic battle loop: it routes
toward the nearest detected opponent or objective and attacks a nearby opponent
when terrain indicates a clear line of sight. Start the loop manually after
entering a match; the notification and app both provide a stop control.

Advanced playstyles, match/menu automation, progression tracking, OCR, and the
desktop settings/queue features are not yet ported.

Build the APK from this directory with Android SDK 35 and Gradle 8.9 or later:

```sh
gradle assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
