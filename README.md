# AgentOS for Android

AgentOS is an Android phone assistant built on the existing Joyride/Skydive accessibility and foreground-session foundation.

## Build

- Android application ID: `com.agentos.sandeep`
- Minimum Android: 8.0 (API 26)
- Target SDK: 35
- Build command: `./gradlew assembleDebug`
- Release command: `./gradlew assembleRelease`

The **Build AgentOS Android APK** GitHub Actions workflow builds a release APK and uploads it as the `agentos-release-apk` artifact.

## AI providers

Open **More options → AI providers** and choose:
- **Hybrid (Groq + Gemini)**: Groq is used first; Gemini is used as a fallback when the Groq request fails.
- **Gemini**: Gemini API.
- **Groq**: Groq OpenAI-compatible API.

Paste the API keys in provider settings. Keys are encrypted using Android Keystore AES-GCM and stored locally. They are not committed to this repository.

Models configured in the app:
- Groq: `qwen/qwen3.8-27b`
- Gemini: `gemini-3.8-flash`

## Phone control

AgentOS uses Android Accessibility to inspect visible, non-sensitive UI elements and perform permitted actions. The action layer includes app launch, visible text reading, structured UI-tree inspection, node tapping, coordinate tapping, swiping, scrolling, back and home navigation, and ordinary text entry.

A floating command panel is available from **More options → Start floating AgentOS**. Android asks the user to grant **Display over other apps** before it can appear. Use its **STOP** control to dismiss the panel.

## Permissions and privacy

AgentOS does not silently grant Android permissions. During setup it explains why a permission is needed and opens the relevant Android settings or system consent screen. The user must approve Accessibility, overlay, microphone, and screen-capture permissions through Android.

Accessibility content is limited to visible UI context. Password fields and detected sensitive input are excluded from screen reading and text entry. AgentOS must not automatically submit payments or enter OTPs, passwords, or UPI PINs. Android's own permission and consent screens remain authoritative.

## Current implementation boundary

Hybrid routing currently means Groq-first with Gemini fallback on Groq request failure. Gemini screenshot/vision fallback is not yet wired into this branch's action loop. Screen-capture consent remains part of the inherited foreground session flow; it is not yet converted into a screenshot-per-action pipeline.
