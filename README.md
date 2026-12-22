# JARVIS VERSION 2.O

An Android voice assistant app (package `com.jarvis.app`) with a futuristic HUD interface,
Gemini Live voice conversations, offline wake-word detection, persistent memory, and
on-device automation for phone, WhatsApp, YouTube and smart-home actions.

- **Language:** Kotlin
- **Min SDK:** 26 (Android 8.0) · **Target/Compile SDK:** 35
- **Architecture:** single-module Android app, `arm64-v8a` ABI
- **Developer / publisher:** Balaram Reddy

## Features

### Voice & AI
- **Gemini Live** real-time voice chat over WebSocket (`GeminiLiveWebSocket`, `GeminiBrain`)
- **Own-device TTS / speech recognition** for offline command handling
- **Offline wake word** powered by Vosk (`com.alphacephei:vosk-android`) with bundled
  English and Telugu Vosk models under `app/src/main/assets/model-*`
- **Owner voice biometrics** — enroll your voice so JARVIS responds only to you
  (`VoiceEnrollmentActivity`, `OwnerVoiceManager`)
- **Conversation languages** with auto-detection for Indian languages
- **AI persona & voice** selection (`PersonaActivity`)
- **Silent execution mode** — run device commands without a spoken reply
- **Cognitive / brain modules** for planning, memory, emotion, reasoning and task orchestration
  (`com.jarvis.app.brain`, `TaskManager`, `AgentTaskEngine`)

### Interface
- HUD home screen with animated orb / orb overlay (`assets/orb.html`, `assets/hud`, `assets/ghost-avatar-v2.html`)
- Chat screen with history (`ChatFragment`, `ChatHistoryBottomSheet`)
- **Overlay avatars** — floating on-screen assistants (`assets/overlay-toys`, `OverlayAvatarActivity`)
- **Hands-free** mode (`HandsFreeActivity`)
- Theme selection, set-today updates feed, task progress overlay
- Native screens under `app/src/main/java/com/jarvis/app/ui`

### Memory & personal data
- Room-backed persistent memory with categories (personal, work, ideas, reminders, preferences,
  contacts, routines, notes) — searchable and clearable (`MemoryActivity`, `MemoryDatabase`)
- Chat history storage
- Notes, bookmarks, reminders, schedules, quick actions, command history
- **Privacy shield** and private-people controls (`PrivacyShieldActivity`, `PrivatePeopleStore`)
- API keys stored encrypted on-device with Android Security Crypto
  (`EncryptedSharedPreferences`, AES-256)

### Automation (`com.jarvis.app.automation`)
- **Accessibility service** for UI automation, tapping and app control (`JarvisAccessibilityService`)
- **Phone control** — open apps/websites (Chrome tabs), calls, contacts (`PhoneControlManager`)
- **WhatsApp** messaging automation (`WhatsAppManager`, `WhatsAppAssistant`, `WhatsAppMessenger`)
- **YouTube** search/playback automation (`YouTubeAutomationManager`, `YouTubeController`)
- **Smart home / SmartThings** device and scene control (`SmartHomeActivity`, `SmartHomeManager`)
- **Reminders, alarms, schedules and boot persistence**
- **Vision / screen tools** — screen capture, screen-signature verification, UI grounding
  (`ScreenCaptureManager`, `UiGroundingEngine`, `VisualTaskOrchestrator`, `ActionVerifier`)
- Utility features: calculator, unit converter, translator, dictionary, QR tools, timer,
  file explorer, device/battery/system info, location & weather, research and data-scraper agents

## Getting started

### Requirements
- Android Studio (or command-line Gradle 8.13 + Android SDK 35)
- JDK 17
- Android device/emulator on `arm64-v8a` (Android 8.0+)

### Build

```bash
./gradlew assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/`.

### Release signing certificate pin

Release builds verify at runtime that the installed APK is signed by the pinned
release certificate. The build fails if the pin is missing or malformed instead
of silently shipping a release whose foreground service refuses to start.

Pin the certificate with a Gradle property or environment variable **before**
building a release. Read the SHA-256 fingerprint from your own release keystore
(never commit keystores or passwords):

```bash
keytool -list -v -keystore /path/to/release.keystore -alias jarvis | grep SHA256
./gradlew assembleRelease \
  -Pjarvis.releaseCertSha256="AA:BB:...:FF"
# or: export JARVIS_RELEASE_CERT_SHA256="AA:BB:...:FF"
```

Colons and lowercase hex are normalized automatically; multiple pins may be
separated by commas, semicolons or newlines. To also verify that a configured
release keystore matches the pin during the build, provide:

- `jarvis.releaseStoreFile` / `JARVIS_RELEASE_STORE_FILE`
- `jarvis.releaseStorePassword` / `JARVIS_RELEASE_STORE_PASSWORD`
- `jarvis.releaseKeyAlias` / `JARVIS_RELEASE_KEY_ALIAS`
- `jarvis.releaseKeyPassword` / `JARVIS_RELEASE_KEY_PASSWORD` (optional if the
  key uses the same password as the keystore)

Use `./gradlew validateReleaseCertificatePin -Pjarvis.releaseCertSha256=...`
to run the check on its own. Keep these values in your local environment or
user-level `~/.gradle/gradle.properties`, not in the repository.

### First run
1. Install and open the app. Grant core permissions (microphone, notifications, overlay,
   location, contacts/SMS/call as needed) from the in-app **System Permissions** screen.
2. Open **Settings ▸ Gemini Live API & Model** and paste a Gemini API key. The key is
   verified against the Gemini API and stored encrypted on the device.
3. Enable the JARVIS **Accessibility Service** for device automation.
4. Optionally record your **Owner Voice** profile so only you can control JARVIS.
5. Say the wake word or use the in-app orb to start a conversation.

> **Note:** The app is designed for personal use. Automation of WhatsApp, YouTube and
> system settings relies on Android accessibility access and on permissions you grant
> explicitly. Review `app/src/main/AndroidManifest.xml` for the full permission list.

## Project structure

```
app/src/main/java/com/jarvis/app/
├── audio/          Voice input, Vosk model handling, audio routing
├── automation/     Accessibility, phone, contacts, WhatsApp, YouTube, commands
├── background/     Foreground conversation service
├── brain/          Cognitive / task orchestration modules
├── data/           Preferences, Room memory database, repositories, chat history
├── network/        Gemini Live WebSocket and models
├── security/       Device identity verification, screen signatures, permissions
├── ui/             Home, chat, memory, settings, voice enrollment, overlay activities
├── util/           Shared helpers
├── vision/         Screen capture and UI grounding
└── *.kt            Feature modules, managers and utilities

app/src/main/assets/   HUD pages, orb/avatar HTML, overlay toys, Vosk models (en-us, te)
app/src/main/res/      Layouts, drawables, themes and strings
```

## Assets & models
- Vosk speech models (`assets/model-en-us`, `assets/model-te`, `assets/model-spk`) come from
  the open-source Vosk project and are bundled for offline recognition.
- HUD / orb / overlay HTML pages are part of this project.
- The model files are large (the largest, `model-te/graph/Gr.fst`, is ~61 MB). GitHub may
  warn about files over 50 MB; consider Git LFS if you plan to update them often.

## License
No license file is currently included. All rights reserved by the author unless stated otherwise.
