# JARVIS Mobile

A Java 17 Android assistant sample with a native animated HUD, speech input/output, OpenAI-compatible provider settings, and opt-in Accessibility-based device actions.

## Build

Open this directory in Android Studio or run `gradle assembleDebug` with JDK 17 and Android SDK 34 installed. The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions uses Gradle 8.2, increments the app version from the workflow run number, and uploads the APK.

Debug builds use the project-local `app/debug.keystore` so CI builds remain installable as in-place updates. This key is for debug/testing builds only; never use it to sign a release APK.

## Configure

Open **Setup** to choose Gemini, OpenRouter, NVIDIA NIM, or a custom OpenAI-compatible endpoint. Add the provider's chat-completions URL, model, key, and system prompt. The API key is encrypted with Android Keystore and only its ciphertext is persisted in app-private SharedPreferences. Network requests use `HttpURLConnection` over HTTPS.

Speech recognition uses Android's installed recognition service. Hindi selects `hi-IN`; Hinglish and English use `en-IN`. Push-to-talk, continuous listening, and optional "Hey Jarvis" wake mode share one recognition loop. Continuous and wake listening run in a microphone foreground service with a persistent Stop notification, so they can continue while the app is minimized. Recognition startup beeps are suppressed by temporarily muting the relevant audio streams and restoring their saved states when recognition becomes ready, ends, errors, or the service is destroyed.

Voice output can use Android's offline TTS, ElevenLabs, or an OpenAI-compatible audio speech endpoint. TTS API keys are encrypted with Android Keystore and stored in app-private SharedPreferences. Online TTS failures are shown in the transcript before falling back to Android TTS; use **Test Voice** in Setup to verify a provider. Speed and pitch controls apply to the offline voice; speed is also sent to compatible online providers.

## Device controls

Enable **JARVIS Phone Control** in Android Accessibility settings before using phone actions. Commands are limited to launching a visible launcher app, Back/Home/Recents, scroll, focused text entry, and coordinate tap/swipe gestures. Accessibility actions run only after a spoken or typed request and enabled service. Shizuku is shown as a status integration and is not required for the app to run.

Provider credentials are not included. Do not commit keys to source control.
