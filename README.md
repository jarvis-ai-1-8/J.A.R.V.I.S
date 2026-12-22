# JARVIS 2.0

A Kotlin/Android voice-assistant project built around fast, hands-free interaction.

## What’s inside

- **Android app (Kotlin)** with modern AndroidX + Material UI.
- **Voice-first flow** for assistant-style interaction.
- **Modular codebase** (`app/src/main/java/com/jarvis/app`) for commands, UI, and assistant logic.
- **Release-ready Gradle setup** (`assembleDebug` / `assembleRelease`).

## Project layout

```text
.
├── app/                  # Android application module
├── gradle/               # Gradle wrapper files
├── build.gradle.kts      # Root Gradle config
├── settings.gradle.kts   # Project settings
└── gradle.properties     # Build properties
```

## Build

```bash
./gradlew :app:assembleDebug
```

Release APK:

```bash
./gradlew :app:assembleRelease
```

> Note: Android SDK/Build Tools and a valid `local.properties` (`sdk.dir=...`) are required.

## Developer

**Balaram Reddy**

---
Made with focus on speed, clarity, and a clean Jarvis-style experience.
