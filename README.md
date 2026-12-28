# Rallery

Локальная галерея для Android: фото, видео, документы и аудио. Ядро на Rust, интерфейс на Kotlin + Jetpack Compose.

## Сборка

Нужны JDK 17, Android SDK 35, NDK 27, Rust и `cargo-ndk`.

```bash
cd rust && cargo test && cd ..
cd android && ./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

На Android 11+ нужен доступ ко всем файлам.
