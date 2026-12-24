package com.alam.jarvis;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class VoiceEngine {
    public interface Listener {
        void onStateChanged(HudCoreView.State state);
        void onPlaybackCompleted();
        void onError(String message);
    }

    private static final String UTTERANCE_ID = "jarvis_fallback_voice";
    private static final int MAX_AUDIO_BYTES = 25 * 1024 * 1024;
    private final Context appContext;
    private final Listener listener;
    private final ExecutorService voiceExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final TextToSpeech fallbackTts;
    private volatile boolean released;
    private boolean fallbackReady;
    private String pendingFallbackText;
    private VoiceSettings pendingFallbackSettings;
    private MediaPlayer mediaPlayer;
    private File activeAudioFile;

    public VoiceEngine(Context context, Listener listener) {
        appContext = context.getApplicationContext();
        this.listener = listener;
        fallbackTts = new TextToSpeech(appContext, status -> mainHandler.post(() -> {
            fallbackReady = status == TextToSpeech.SUCCESS;
            if (fallbackReady && pendingFallbackText != null) {
                String text = pendingFallbackText;
                VoiceSettings settings = pendingFallbackSettings;
                pendingFallbackText = null;
                pendingFallbackSettings = null;
                playFallback(text, settings);
            } else if (!fallbackReady && pendingFallbackText != null) {
                pendingFallbackText = null;
                pendingFallbackSettings = null;
                completePlayback();
            }
        }));
        fallbackTts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String utteranceId) {
                notifyState(HudCoreView.State.SPEAKING);
            }
            @Override public void onDone(String utteranceId) {
                completePlayback();
            }
            @Override public void onError(String utteranceId) {
                completePlayback();
            }
        });
    }

    public void speak(String text) {
        if (released || text == null || text.trim().isEmpty()) {
            notifyState(HudCoreView.State.IDLE);
            notifyCompleted();
            return;
        }
        try {
            voiceExecutor.execute(() -> {
                VoiceSettings settings = loadSettings();
                speakWithSettings(text, settings);
            });
        } catch (RuntimeException e) {
            notifyState(HudCoreView.State.IDLE);
            notifyCompleted();
        }
    }

    public void testVoice(String text, int provider, String baseUrl, String apiKey, String voice,
                          int pitch, int speed, int language) {
        VoiceSettings settings = new VoiceSettings();
        settings.provider = provider;
        settings.baseUrl = baseUrl;
        settings.apiKey = apiKey == null ? "" : apiKey.trim();
        settings.voice = voice;
        settings.pitch = pitch;
        settings.speed = speed;
        settings.language = language;
        try {
            voiceExecutor.execute(() -> speakWithSettings(text, settings));
        } catch (RuntimeException e) {
            notifyError("TTS Error: voice engine is shutting down.");
        }
    }

    private void speakWithSettings(String text, VoiceSettings settings) {
        if (settings.error != null) notifyError(settings.error);
        if (settings.provider == 0) {
            playFallbackLater(text, settings);
            return;
        }
        if (settings.apiKey.isEmpty()) {
            notifyError("TTS Error: API key is missing; using Android offline TTS.");
            playFallbackLater(text, settings);
            return;
        }
        File audioFile = null;
        try {
            audioFile = requestAudio(text, settings);
            File readyFile = audioFile;
            mainHandler.post(() -> playAudioFile(readyFile, text, settings));
        } catch (Exception e) {
            if (audioFile != null) audioFile.delete();
            String message = e.getMessage();
            notifyError(message == null || message.trim().isEmpty()
                    ? "TTS Error: network request failed; using Android offline TTS."
                    : message);
            playFallbackLater(text, settings);
        }
    }

    private VoiceSettings loadSettings() {
        VoiceSettings settings = new VoiceSettings();
        try {
            android.content.SharedPreferences prefs = AssistantConfig.preferences(appContext);
            settings.provider = prefs.getInt(AssistantConfig.TTS_PROVIDER, 0);
            settings.baseUrl = prefs.getString(AssistantConfig.TTS_BASE_URL,
                    AssistantConfig.defaultTtsUrl(settings.provider == 0 ? 1 : settings.provider));
            settings.voice = prefs.getString(AssistantConfig.TTS_VOICE,
                    AssistantConfig.defaultTtsVoice(settings.provider == 0 ? 1 : settings.provider));
            settings.pitch = prefs.getInt(AssistantConfig.PITCH, 100);
            settings.speed = prefs.getInt(AssistantConfig.SPEED, 100);
            settings.language = prefs.getInt(AssistantConfig.LANGUAGE, 2);
            settings.apiKey = ApiKeyStore.readTts(appContext).trim();
        } catch (Exception e) {
            settings.error = "TTS Error: saved voice settings could not be read; using Android offline TTS.";
            settings.provider = 0;
            settings.apiKey = "";
        }
        return settings;
    }

    private File requestAudio(String text, VoiceSettings settings) throws Exception {
        String baseUrl = settings.baseUrl == null ? "" : settings.baseUrl.trim();
        if (baseUrl.isEmpty()) throw new IOException("TTS Base URL is empty.");
        HttpURLConnection connection = null;
        File audioFile = File.createTempFile("jarvis-voice-", ".mp3", appContext.getCacheDir());
        boolean complete = false;
        try {
            String endpoint = settings.provider == 1
                    ? elevenLabsEndpoint(baseUrl, settings.voice)
                    : baseUrl;
            connection = (HttpURLConnection) new URL(endpoint).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(45000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "audio/mpeg");
            if (settings.provider == 1) {
                connection.setRequestProperty("xi-api-key", settings.apiKey);
            } else {
                connection.setRequestProperty("Authorization", "Bearer " + settings.apiKey);
            }

            JSONObject payload = new JSONObject().put("text", text);
            if (settings.provider == 1) {
                payload.put("model_id", "eleven_multilingual_v2");
                payload.put("voice_settings", new JSONObject()
                        .put("stability", 0.5)
                        .put("similarity_boost", 0.75));
            } else {
                payload.put("model", "tts-1")
                        .put("voice", settings.voice == null || settings.voice.trim().isEmpty() ? "alloy" : settings.voice.trim())
                        .put("speed", Math.max(0.5, Math.min(2.0, settings.speed / 100.0)))
                        .put("response_format", "mp3");
            }
            try (OutputStream output = connection.getOutputStream()) {
                output.write(payload.toString().getBytes(StandardCharsets.UTF_8));
            }

            int status = connection.getResponseCode();
            String contentType = connection.getContentType();
            if (status < 200 || status >= 300) {
                String body = readErrorBody(connection.getErrorStream());
                throw new IOException("TTS Error " + status + ": "
                        + (body.isEmpty() ? "provider rejected the request." : body));
            }
            if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("json")) {
                String body = readErrorBody(connection.getInputStream());
                throw new IOException("TTS Error " + status + ": "
                        + (body.isEmpty() ? "provider returned JSON instead of audio." : body));
            }
            long declaredSize = connection.getContentLengthLong();
            if (declaredSize > MAX_AUDIO_BYTES) throw new IOException("TTS response exceeds the audio size limit.");
            try (InputStream input = connection.getInputStream();
                 FileOutputStream output = new FileOutputStream(audioFile)) {
                byte[] buffer = new byte[8192];
                int count;
                long total = 0;
                while ((count = input.read(buffer)) != -1) {
                    total += count;
                    if (total > MAX_AUDIO_BYTES) throw new IOException("TTS response exceeds the audio size limit.");
                    output.write(buffer, 0, count);
                }
            }
            complete = true;
            return audioFile;
        } finally {
            if (connection != null) connection.disconnect();
            if (!complete) audioFile.delete();
        }
    }

    private String readErrorBody(InputStream input) throws IOException {
        if (input == null) return "";
        try (InputStream stream = input) {
            byte[] buffer = new byte[8192];
            int count = stream.read(buffer);
            return count <= 0 ? "" : new String(buffer, 0, count, StandardCharsets.UTF_8).trim();
        }
    }

    private String elevenLabsEndpoint(String baseUrl, String voice) throws Exception {
        String voiceId = voice == null || voice.trim().isEmpty() ? AssistantConfig.defaultTtsVoice(1) : voice.trim();
        String encodedVoice = URLEncoder.encode(voiceId, StandardCharsets.UTF_8.name());
        String normalizedUrl = baseUrl.replaceAll("/+$", "");
        if (normalizedUrl.contains("{voice_id}")) return normalizedUrl.replace("{voice_id}", encodedVoice);
        if (normalizedUrl.endsWith("/text-to-speech")) return normalizedUrl + "/" + encodedVoice;
        return normalizedUrl;
    }

    private void playAudioFile(File audioFile, String text, VoiceSettings settings) {
        if (released) {
            audioFile.delete();
            return;
        }
        releaseMediaPlayer();
        activeAudioFile = audioFile;
        try {
            MediaPlayer player = new MediaPlayer();
            mediaPlayer = player;
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            player.setDataSource(audioFile.getAbsolutePath());
            player.setOnPreparedListener(prepared -> {
                if (released) {
                    releaseMediaPlayer();
                    return;
                }
                notifyState(HudCoreView.State.SPEAKING);
                prepared.start();
            });
            player.setOnCompletionListener(completed -> {
                releaseMediaPlayer();
                notifyState(HudCoreView.State.IDLE);
                notifyCompleted();
            });
            player.setOnErrorListener((failed, what, extra) -> {
                releaseMediaPlayer();
                playFallback(text, settings);
                return true;
            });
            player.prepareAsync();
        } catch (Exception e) {
            releaseMediaPlayer();
            playFallback(text, settings);
        }
    }

    private void playFallbackLater(String text, VoiceSettings settings) {
        mainHandler.post(() -> playFallback(text, settings));
    }

    private void playFallback(String text, VoiceSettings settings) {
        if (released) return;
        if (!fallbackReady) {
            pendingFallbackText = text;
            pendingFallbackSettings = settings;
            return;
        }
        try {
            fallbackTts.setPitch(Math.max(0.5f, Math.min(2.0f, settings.pitch / 100f)));
            fallbackTts.setSpeechRate(Math.max(0.5f, Math.min(2.0f, settings.speed / 100f)));
            Locale locale = settings.language == 0 ? new Locale("hi", "IN") : new Locale("en", "IN");
            fallbackTts.setLanguage(locale);
            int result = fallbackTts.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID);
            if (result == TextToSpeech.ERROR) completePlayback();
        } catch (Exception e) {
            completePlayback();
        }
    }

    private void completePlayback() {
        mainHandler.post(() -> {
            releaseMediaPlayer();
            notifyState(HudCoreView.State.IDLE);
            notifyCompleted();
        });
    }

    private void notifyState(HudCoreView.State state) {
        mainHandler.post(() -> {
            if (!released && listener != null) listener.onStateChanged(state);
        });
    }

    private void notifyCompleted() {
        mainHandler.post(() -> {
            if (!released && listener != null) listener.onPlaybackCompleted();
        });
    }

    private void notifyError(String message) {
        mainHandler.post(() -> {
            if (!released && listener != null) listener.onError(message);
        });
    }

    private void releaseMediaPlayer() {
        if (mediaPlayer != null) {
            try {
                mediaPlayer.setOnCompletionListener(null);
                mediaPlayer.setOnErrorListener(null);
                mediaPlayer.setOnPreparedListener(null);
                mediaPlayer.reset();
                mediaPlayer.release();
            } catch (Exception ignored) { }
            mediaPlayer = null;
        }
        if (activeAudioFile != null) {
            activeAudioFile.delete();
            activeAudioFile = null;
        }
    }

    public void release() {
        released = true;
        voiceExecutor.shutdownNow();
        mainHandler.post(() -> {
            pendingFallbackText = null;
            pendingFallbackSettings = null;
            releaseMediaPlayer();
            try {
                fallbackTts.stop();
                fallbackTts.shutdown();
            } catch (Exception ignored) { }
        });
    }

    private static final class VoiceSettings {
        int provider;
        String baseUrl;
        String apiKey = "";
        String voice;
        int pitch = 100;
        int speed = 100;
        int language = 2;
        String error;
    }
}
