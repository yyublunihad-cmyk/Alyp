# Alyp for Android

The Android app currently provides the platform foundation for a native port:

- user-approved screen capture through `MediaProjection`;
- touch taps and swipes through an explicitly enabled Accessibility Service;
- a live screen preview in the app.

The Alyp game-reading and decision engine is not yet ported. The existing
Python/C++ engine, Electron interface, and desktop ADB session orchestration
remain desktop-only. This app therefore does not yet play the game or include
the existing bot features.

Build the APK from this directory with Android SDK 35 and Gradle 8.9 or later:

```sh
gradle assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
