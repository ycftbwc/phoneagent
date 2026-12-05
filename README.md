# PhoneAgent

An integrated agentic Android assistant harness powered by **Gemini Flash Lite Latest** (text/tool mode) and **Gemini 3.8 Live** (real-time bidirectional voice mode), using **Shizuku** or **root** (`Magisk`, `KernelSU`, `APatch`) when available and falling back seamlessly to native Android APIs and on-demand permissions.

## Key Capabilities

- **Layered Privilege Engine**
  - **Shizuku** (`dev.rikka.shizuku` UserService via AIDL)
  - **Root (`su`)** with automatic detection for Magisk, KernelSU, KernelSU Next, and APatch
  - **Native Android APIs & Fallbacks** (AudioManager, CameraManager, AlarmClock, PackageManager, Contacts, Calendar, SmsManager, optional Accessibility & NotificationListener services)
- **Three-Tier Security & Confirmation Policy**
  - **Ask on Risky** *(default)*: Read-only/whitelisted shell commands (`dumpsys`, `getprop`, `pm list`, `settings get`, `ip addr`, `logcat -d`, etc.) and safe assistant actions run immediately; mutating or dangerous actions prompt with risk level and Allow Once / Allow Session / Deny controls.
  - **Auto (Agent Decides)**: Whitelisted commands run automatically; the agent flags risky operations for user approval, while `CRITICAL` destructive commands remain guarded.
  - **No Prompts**: Confirmation prompts disabled (all executions remain redacted and logged in the in-app Audit Log).
- **Commuter-First Design**
  - High-contrast dark interface with large thumb-zone controls and 1-tap quick actions.
  - Dedicated **Live Voice (`gemini-3.8-live`)** foreground service with hardware AEC/Noise Suppression, Bus/Metro RMS VAD Noise Guard, Push-to-Talk mode, and Earpiece/Headset vs Speakerphone routing.
- **Privacy & Clean Packaging**
  - Gemini API key is encrypted at rest via `AndroidKeyStore` AES-256-GCM.
  - `SecretRedactor` masks API keys, bearer tokens, and secrets from logs, UI traces, and errors.
  - APK builds strip encrypted dependency blocks (`dependenciesInfo.includeInApk = false`), VCS metadata (`vcsInfo.include = false`), and archive timestamps.

## Building via GitHub Actions

Push to `main` or trigger **Build PhoneAgent APK** (`workflow_dispatch`) in GitHub Actions to run unit tests (`testDebugUnitTest`), lint (`lintDebug`), and produce both `phoneagent-debug-apk` and `phoneagent-release-apk` artifacts.
