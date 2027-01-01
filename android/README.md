# Jarvis Mobile

Jarvis Mobile runs its assistant logic on the phone. It sends text or speech-recognized messages directly to Groq or Gemini when an API key is configured, has offline rules for time/date, opening apps, YouTube, and calls, and executes supported actions with Android intents. No PC or FastAPI server is required.

## Configure

Install the APK, open Jarvis Mobile, and enter your Groq (`gsk_...`) or Gemini (`AIza...`) API key. Without a cloud key, offline rules still work; Android's speech-recognition provider may itself require connectivity. To use the "Jarvis" wake word, enter a Picovoice AccessKey, grant microphone and notification permissions, and enable Driving Mode. Android may also ask whether the app can ignore battery optimizations.

Enable Full Control in Android Accessibility settings to allow in-app text entry and WhatsApp's Send-button automation. Calls and contact-based WhatsApp actions require Contacts permission; placing a call also requires Phone permission. Calls use Android's direct-call intent.

API keys are saved in app-private preferences (not encrypted by the app). Do not share the device or APK with untrusted users. Accessibility access can inspect and interact with other apps' screens; only enable it if you accept that access.

Wake-word detection uses a foreground microphone service and a persistent notification. Android, device vendors, or battery settings can still stop or restrict background microphone use. Boot and other system broadcasts attempt to restart Driving Mode, but newer Android versions may block microphone foreground-service starts from the background; no app can guarantee continuous wake-word availability in those conditions. The battery-optimization prompt is shown at most once.

## Build the APK

Open this `android/` directory in Android Studio and build the `app` debug variant. The APK is produced at `app/build/outputs/apk/debug/app-debug.apk`. For a physical device, install that APK and grant microphone permission when prompted. Debug builds are for testing; a release APK must be signed before distribution.

GitHub Actions also builds the debug APK on pushes to `main` and on manual workflow dispatch. Download the `JarvisMobile-APK` artifact from the completed workflow run.
