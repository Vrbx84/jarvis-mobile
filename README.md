# JARVIS Mobile

A Java 17 Android assistant sample with a native animated HUD, speech input/output, OpenAI-compatible provider settings, and opt-in Accessibility-based device actions.

## Build

Open this directory in Android Studio or run `gradle assembleDebug` with JDK 17 and Android SDK 34 installed. The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions builds and uploads the same APK.

## Configure

Open **Setup** to choose Gemini, OpenRouter, NVIDIA NIM, or a custom OpenAI-compatible endpoint. Add the provider's chat-completions URL, model, key, and system prompt. The API key is encrypted with Android Keystore and only its ciphertext is persisted in app-private SharedPreferences. Network requests use `HttpURLConnection` over HTTPS.

Speech recognition uses Android's installed recognition service. Hindi selects `hi-IN`; Hinglish and English use `en-IN`. The push-to-talk control starts one recognition session; continuous listening is separately opt-in. TTS pitch and speed are available in Setup.

## Device controls

Enable **JARVIS Phone Control** in Android Accessibility settings before using phone actions. Commands are limited to launching a visible launcher app, Back/Home/Recents, scroll, focused text entry, and coordinate tap/swipe gestures. Accessibility actions run only after a spoken or typed request and enabled service. Shizuku is shown as a status integration and is not required for the app to run.

Provider credentials are not included. Do not commit keys to source control.
