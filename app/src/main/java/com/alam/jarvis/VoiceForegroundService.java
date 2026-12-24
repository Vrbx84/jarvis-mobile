package com.alam.jarvis;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class VoiceForegroundService extends Service {
    public static final String ACTION_EVENT = "com.alam.jarvis.VOICE_EVENT";
    public static final String ACTION_START = "com.alam.jarvis.START_VOICE";
    public static final String ACTION_PUSH_TO_TALK = "com.alam.jarvis.PUSH_TO_TALK";
    public static final String ACTION_STOP = "com.alam.jarvis.STOP_VOICE";
    public static final String EXTRA_STATE = "state";
    public static final String EXTRA_SPEAKER = "speaker";
    public static final String EXTRA_TEXT = "text";

    private static final String CHANNEL_ID = "jarvis_voice_service";
    private static final int NOTIFICATION_ID = 7301;
    private static final String WAKE_LOCK_TAG = "jarvis:VoiceForegroundService";
    private static final int[] BEEP_STREAMS = {
            AudioManager.STREAM_SYSTEM, AudioManager.STREAM_NOTIFICATION
    };

    private final ExecutorService settingsExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService networkExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final int[] savedVolumes = new int[BEEP_STREAMS.length];
    private final boolean[] savedMuteStates = new boolean[BEEP_STREAMS.length];
    private final boolean[] savedStreamStates = new boolean[BEEP_STREAMS.length];
    private SpeechRecognizer speechRecognizer;
    private VoiceEngine voiceEngine;
    private PowerManager.WakeLock wakeLock;
    private boolean foreground;
    private boolean serviceStopped;
    private boolean continuous;
    private boolean wakeWordMode;
    private boolean awaitingWakeCommand;
    private boolean pushToTalkSession;
    private boolean isListening;
    private boolean startPending;
    private boolean audioWasSuppressed;
    private int languageSelection = 2;
    private Runnable restartRunnable;
    private String notificationStatus = "JARVIS Active: Starting";

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        acquireWakeLock();
        voiceEngine = new VoiceEngine(this, new VoiceEngine.Listener() {
            @Override
            public void onStateChanged(HudCoreView.State state) {
                if (state == HudCoreView.State.SPEAKING) {
                    restoreRecognitionAudio();
                    setNotificationStatus("JARVIS Active: Speaking");
                } else if (state == HudCoreView.State.IDLE && backgroundListeningEnabled()) {
                    setNotificationStatus("JARVIS Active: Waiting");
                }
                broadcastState(state);
            }

            @Override
            public void onPlaybackCompleted() {
                if (backgroundListeningEnabled()) restartListeningAfter(1000);
                else finishSession();
            }

            @Override
            public void onError(String message) {
                setNotificationStatus("Paused: " + message);
                broadcastTranscript("JARVIS", message);
            }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopSession();
            return START_STICKY;
        }
        serviceStopped = false;
        if (ACTION_PUSH_TO_TALK.equals(action)) pushToTalkSession = true;
        if (!ensureForeground()) {
            stopSelf();
            return START_STICKY;
        }
        loadModesAndStart();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private boolean ensureForeground() {
        if (foreground) return true;
        try {
            createNotificationChannel();
            Notification notification = buildNotification();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
            foreground = true;
            return true;
        } catch (Exception | LinkageError e) {
            String message = "Could not start foreground voice service.";
            setNotificationStatus("Paused: " + message);
            broadcastTranscript("JARVIS", message + " Check microphone and notification permissions.");
            return false;
        }
    }

    private void acquireWakeLock() {
        try {
            PowerManager powerManager = (PowerManager) getSystemService(POWER_SERVICE);
            if (powerManager == null) {
                setNotificationStatus("Paused: wake lock unavailable");
                broadcastTranscript("JARVIS", "Wake lock unavailable; background listening may pause when the screen turns off.");
                return;
            }
            wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG);
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire();
        } catch (Exception | LinkageError e) {
            wakeLock = null;
            setNotificationStatus("Paused: wake lock unavailable");
            broadcastTranscript("JARVIS", "Could not acquire the background listening wake lock.");
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        try {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                    "JARVIS background voice", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Persistent notification while JARVIS listens for voice commands.");
            channel.setShowBadge(false);
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.createNotificationChannel(channel);
        } catch (Exception ignored) { }
    }

    private Notification buildNotification() {
        Intent openApp = new Intent(this, MainActivity.class);
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, openApp,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stopIntent = new Intent(this, VoiceForegroundService.class).setAction(ACTION_STOP);
        PendingIntent stopPendingIntent = PendingIntent.getService(this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("JARVIS Mobile")
                .setContentText(notificationStatus)
                .setStyle(new Notification.BigTextStyle().bigText(notificationStatus))
                .setCategory(Notification.CATEGORY_SERVICE)
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPendingIntent)
                .build();
    }

    private void loadModesAndStart() {
        try {
            settingsExecutor.execute(() -> {
                android.content.SharedPreferences prefs = AssistantConfig.preferences(getApplicationContext());
                boolean loadedContinuous = prefs.getBoolean(AssistantConfig.CONTINUOUS, false);
                boolean loadedWake = prefs.getBoolean(AssistantConfig.WAKE_WORD, false);
                int loadedLanguage = prefs.getInt(AssistantConfig.LANGUAGE, 2);
                mainHandler.post(() -> {
                    if (serviceStopped) return;
                    continuous = loadedContinuous;
                    wakeWordMode = loadedWake;
                    languageSelection = loadedLanguage;
                    if (pushToTalkSession || backgroundListeningEnabled()) {
                        if (isListening) broadcastState(HudCoreView.State.LISTENING);
                        else beginListening();
                    }
                    else finishSession();
                });
            });
        } catch (RuntimeException e) {
            broadcastTranscript("JARVIS", "Could not load voice settings.");
        }
    }

    private boolean backgroundListeningEnabled() {
        return continuous || wakeWordMode;
    }

    private void beginListening() {
        if (isListening || startPending || serviceStopped) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(this::beginListening);
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            setNotificationStatus("Paused: microphone permission required");
            broadcastTranscript("JARVIS", "Microphone permission is required for voice control.");
            if (!backgroundListeningEnabled() && !pushToTalkSession) finishSession();
            return;
        }
        try {
            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                setNotificationStatus("Paused: speech recognition unavailable");
                broadcastTranscript("JARVIS", "Speech recognition is not available on this device.");
                if (!backgroundListeningEnabled() && !pushToTalkSession) finishSession();
                return;
            }
            startPending = true;
            mainHandler.post(() -> {
                if (serviceStopped || isListening || !startPending) {
                    startPending = false;
                    return;
                }
                try {
                    if (speechRecognizer == null) {
                        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
                        speechRecognizer.setRecognitionListener(new RecognitionListener() {
                            @Override public void onReadyForSpeech(Bundle params) {
                                if (serviceStopped) return;
                                startPending = false;
                                isListening = true;
                                setNotificationStatus("JARVIS Active: Listening");
                                broadcastState(HudCoreView.State.LISTENING);
                            }
                            @Override public void onBeginningOfSpeech() { }
                            @Override public void onRmsChanged(float rmsdB) { }
                            @Override public void onBufferReceived(byte[] buffer) { }
                            @Override public void onEndOfSpeech() { }
                            @Override public void onError(int error) {
                                if (serviceStopped) return;
                                startPending = false;
                                isListening = false;
                                if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) destroySpeechRecognizer();
                                if (backgroundListeningEnabled()) {
                                    setNotificationStatus("Paused: recognition retry (" + error + ")");
                                    restartListeningAfter(error == SpeechRecognizer.ERROR_NO_MATCH
                                            || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                                            || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ? 1500 : 1000);
                                } else {
                                    setNotificationStatus("Paused: listening stopped");
                                    finishSession();
                                }
                            }
                            @Override public void onResults(Bundle results) {
                                if (serviceStopped) return;
                                startPending = false;
                                isListening = false;
                                ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                                if (matches == null || matches.isEmpty()) {
                                    if (backgroundListeningEnabled()) restartListeningAfter(1500);
                                    else finishSession();
                                    return;
                                }
                                handleRecognizedSpeech(matches.get(0));
                            }
                            @Override public void onPartialResults(Bundle partialResults) { }
                            @Override public void onEvent(int eventType, Bundle params) { }
                        });
                    }
                    Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                    intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                    intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageSelection == 0 ? "hi-IN" : "en-IN");
                    intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
                    intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L);
                    intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L);
                    muteRecognitionBeepStreams();
                    isListening = true;
                    startPending = false;
                    setNotificationStatus("JARVIS Active: Starting listening");
                    speechRecognizer.startListening(intent);
                    broadcastState(HudCoreView.State.LISTENING);
                } catch (Exception | LinkageError e) {
                    startPending = false;
                    isListening = false;
                    destroySpeechRecognizer();
                    setNotificationStatus("Paused: speech recognition could not start");
                    broadcastTranscript("JARVIS", "Could not start speech recognition.");
                    if (backgroundListeningEnabled()) restartListeningAfter(1500);
                    else finishSession();
                }
            });
        } catch (Exception | LinkageError e) {
            startPending = false;
            setNotificationStatus("Paused: speech recognition could not start");
            broadcastTranscript("JARVIS", "Could not schedule speech recognition.");
            if (backgroundListeningEnabled()) restartListeningAfter(1500);
            else finishSession();
        }
    }

    private void handleRecognizedSpeech(String recognized) {
        if (wakeWordMode && !pushToTalkSession && !awaitingWakeCommand) {
            String command = extractWakeCommand(recognized);
            if (command == null) {
                broadcastState(HudCoreView.State.IDLE);
                restartListeningAfter(1000);
                return;
            }
            if (command.isEmpty()) {
                awaitingWakeCommand = true;
                broadcastTranscript("JARVIS", "Go ahead, I'm listening.");
                broadcastState(HudCoreView.State.LISTENING);
                restartListeningAfter(1000);
                return;
            }
            pushToTalkSession = false;
            handleUserText(command);
            return;
        }
        awaitingWakeCommand = false;
        pushToTalkSession = false;
        handleUserText(recognized);
    }

    private String extractWakeCommand(String recognized) {
        String lower = recognized.toLowerCase(Locale.ROOT);
        int start = lower.indexOf("hey jarvis");
        int prefixLength = "hey jarvis".length();
        if (start < 0) {
            start = lower.indexOf("jarvis");
            prefixLength = "jarvis".length();
        }
        if (start < 0) return null;
        return recognized.substring(start + prefixLength).replaceFirst("^[\\s,.:;!?-]+", "").trim();
    }

    private void muteRecognitionBeepStreams() {
        if (audioWasSuppressed) return;
        try {
            AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (audio == null) return;
            boolean stateAvailable = false;
            for (int i = 0; i < BEEP_STREAMS.length; i++) {
                savedStreamStates[i] = false;
                try {
                    savedVolumes[i] = audio.getStreamVolume(BEEP_STREAMS[i]);
                    savedMuteStates[i] = audio.isStreamMute(BEEP_STREAMS[i]);
                    savedStreamStates[i] = true;
                    stateAvailable = true;
                } catch (Exception ignored) {
                    savedVolumes[i] = -1;
                }
            }
            if (!stateAvailable) return;
            audioWasSuppressed = true;
            for (int i = 0; i < BEEP_STREAMS.length; i++) {
                if (!savedStreamStates[i]) continue;
                try {
                    audio.adjustStreamVolume(BEEP_STREAMS[i], AudioManager.ADJUST_MUTE, 0);
                } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
    }

    private void restoreRecognitionAudio() {
        if (!audioWasSuppressed) return;
        try {
            AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (audio == null) return;
            for (int i = 0; i < BEEP_STREAMS.length; i++) {
                if (!savedStreamStates[i]) continue;
                try {
                    audio.adjustStreamVolume(BEEP_STREAMS[i],
                            savedMuteStates[i] ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
                    if (savedVolumes[i] >= 0) audio.setStreamVolume(BEEP_STREAMS[i], savedVolumes[i], 0);
                } catch (Exception ignored) { }
            }
        } catch (Exception ignored) {
        } finally {
            audioWasSuppressed = false;
        }
    }

    private void restartListeningAfter(long delay) {
        if (!backgroundListeningEnabled() || serviceStopped) return;
        if (restartRunnable != null) mainHandler.removeCallbacks(restartRunnable);
        restartRunnable = () -> {
            if (backgroundListeningEnabled() && !isListening && !serviceStopped) beginListening();
        };
        mainHandler.postDelayed(restartRunnable, delay);
    }

    private void handleUserText(String text) {
        broadcastTranscript("YOU", text);
        String localCommand = localPhoneCommand(text);
        if (localCommand != null) {
            boolean completed = executePhoneCommand(localCommand);
            String result = completed ? "Phone command completed."
                    : isAccessibilityEnabled()
                    ? "Accessibility is enabled, but this action could not be completed."
                    : "Enable JARVIS Accessibility in Android Settings to use phone controls.";
            broadcastTranscript("JARVIS", result);
            voiceEngine.speak(result);
            return;
        }

        broadcastState(HudCoreView.State.THINKING);
        try {
            networkExecutor.execute(() -> {
                try {
                    String answer = requestAssistant(text);
                    JSONObject tool = parseTool(answer);
                    if (tool != null) {
                        String command = commandFromTool(tool);
                        boolean completed = executePhoneCommand(command);
                        String result = completed ? "Done."
                                : isAccessibilityEnabled()
                                ? "Accessibility is enabled, but this action could not be completed."
                                : "Enable JARVIS Accessibility in Android Settings to use phone controls.";
                        broadcastTranscript("JARVIS", result);
                        voiceEngine.speak(result);
                    } else {
                        broadcastTranscript("JARVIS", answer);
                        voiceEngine.speak(answer);
                    }
                } catch (Exception e) {
                    String message = "Request failed: " + safeMessage(e);
                    broadcastTranscript("JARVIS", message);
                    voiceEngine.speak(message);
                }
            });
        } catch (RuntimeException e) {
            broadcastTranscript("JARVIS", "Assistant is unavailable right now.");
            finishSession();
        }
    }

    private String localPhoneCommand(String text) {
        String normalized = text.trim().toLowerCase(Locale.ROOT);
        String scroll = normalizeScrollCommand(text);
        if (scroll != null) return scroll;
        if (normalized.equals("back") || normalized.equals("go back")
                || normalized.equals("home") || normalized.equals("go home")
                || normalized.equals("recents") || normalized.equals("recent apps")
                || normalized.equals("scroll up") || normalized.equals("scroll down")
                || normalized.startsWith("open app ") || normalized.startsWith("tap ")
                || normalized.startsWith("swipe ") || normalized.startsWith("type ")) return text;
        return null;
    }

    private String normalizeScrollCommand(String input) {
        String normalized = input.toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}\\s]", " ")
                .replaceAll("\\s+", " ").trim();
        if (!normalized.contains("scroll") && !normalized.contains("स्क्रॉल")) return null;
        if (containsAny(normalized, "upar", "upward", "ऊपर", "اوپر")) return "scroll up";
        if (containsAny(normalized, "downward", "down", "neeche", "niche", "nicha", "nature", "नीचे", "नीचें")) {
            return "scroll down";
        }
        return null;
    }

    private boolean containsAny(String text, String... words) {
        for (String word : words) if (text.contains(word)) return true;
        return false;
    }

    private boolean executePhoneCommand(String command) {
        try {
            AutomationService service = AutomationService.getInstance();
            return service != null && service.execute(command);
        } catch (Exception | LinkageError e) {
            return false;
        }
    }

    private boolean isAccessibilityEnabled() {
        try {
            String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            String component = getPackageName() + "/" + AutomationService.class.getName();
            return enabled != null && enabled.toLowerCase(Locale.ROOT).contains(component.toLowerCase(Locale.ROOT));
        } catch (Exception e) {
            return false;
        }
    }

    private String requestAssistant(String userText) throws Exception {
        android.content.SharedPreferences prefs = AssistantConfig.preferences(getApplicationContext());
        String endpoint = prefs.getString(AssistantConfig.BASE_URL, AssistantConfig.defaultUrl(0)).trim();
        String apiKey = ApiKeyStore.read(getApplicationContext()).trim();
        String model = prefs.getString(AssistantConfig.MODEL, AssistantConfig.defaultModel(0)).trim();
        String system = prefs.getString(AssistantConfig.SYSTEM_PROMPT, AssistantConfig.DEFAULT_PROMPT);
        if (endpoint.isEmpty() || model.isEmpty()) throw new IllegalStateException("Set a Base URL and model in Setup.");
        if (apiKey.isEmpty()) throw new IllegalStateException("Add an API key in Setup.");

        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(endpoint).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Authorization", "Bearer " + apiKey);
            connection.setRequestProperty("Accept", "application/json");
            JSONArray messages = new JSONArray()
                    .put(new JSONObject().put("role", "system").put("content", system
                            + " For requested phone controls, respond only with a JSON object such as {\"tool\":\"home\"}, "
                            + "{\"tool\":\"back\"}, {\"tool\":\"recents\"}, {\"tool\":\"scroll\",\"direction\":\"down\"}, "
                            + "{\"tool\":\"type\",\"text\":\"...\"}, {\"tool\":\"tap\",\"x\":100,\"y\":200}, "
                            + "{\"tool\":\"swipe\",\"x1\":100,\"y1\":600,\"x2\":100,\"y2\":200}, "
                            + "or {\"tool\":\"open_app\",\"app\":\"...\"}."));
            messages.put(new JSONObject().put("role", "user").put("content", userText));
            JSONObject payload = new JSONObject().put("model", model).put("messages", messages);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(payload.toString().getBytes(StandardCharsets.UTF_8));
            }
            int status = connection.getResponseCode();
            InputStream response = status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream();
            String body = readFully(response);
            if (status < 200 || status >= 300) throw new IllegalStateException("Provider HTTP " + status + ": " + errorSummary(body));
            return new JSONObject(body).getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").getString("content").trim();
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private JSONObject parseTool(String content) {
        try {
            String trimmed = content.trim();
            if (trimmed.startsWith("```")) {
                trimmed = trimmed.replaceFirst("^```(?:json)?\\s*", "").replaceFirst("\\s*```$", "");
            }
            JSONObject object = new JSONObject(trimmed);
            return object.has("tool") ? object : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private String commandFromTool(JSONObject tool) throws Exception {
        String name = tool.getString("tool");
        switch (name) {
            case "home": return "home";
            case "back": return "back";
            case "recents": return "recents";
            case "scroll":
                return "scroll " + (tool.optString("direction", "down").equalsIgnoreCase("up") ? "up" : "down");
            case "type": return "type " + tool.getString("text");
            case "tap": return "tap " + tool.getDouble("x") + " " + tool.getDouble("y");
            case "swipe": return "swipe " + tool.getDouble("x1") + " " + tool.getDouble("y1")
                    + " " + tool.getDouble("x2") + " " + tool.getDouble("y2");
            case "open_app": return "open app " + tool.getString("app");
            default: throw new IllegalArgumentException("Unsupported phone tool.");
        }
    }

    private void broadcastState(HudCoreView.State state) {
        switch (state) {
            case LISTENING:
                setNotificationStatus("JARVIS Active: Listening");
                break;
            case THINKING:
                setNotificationStatus("JARVIS Active: Processing");
                break;
            case SPEAKING:
                setNotificationStatus("JARVIS Active: Speaking");
                break;
            default:
                if (backgroundListeningEnabled()) setNotificationStatus("JARVIS Active: Waiting");
                break;
        }
        sendEvent(intent -> intent.putExtra(EXTRA_STATE, state.name()));
    }

    private void setNotificationStatus(String status) {
        String normalized = status == null ? "" : status.trim();
        if (normalized.isEmpty()) normalized = "Paused: status unavailable";
        notificationStatus = normalized.length() > 160 ? normalized.substring(0, 157) + "..." : normalized;
        if (!foreground) return;
        try {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.notify(NOTIFICATION_ID, buildNotification());
        } catch (Exception | LinkageError ignored) { }
    }

    private void broadcastTranscript(String speaker, String text) {
        sendEvent(intent -> intent.putExtra(EXTRA_SPEAKER, speaker).putExtra(EXTRA_TEXT, text));
    }

    private void sendEvent(java.util.function.Consumer<Intent> populate) {
        try {
            Intent event = new Intent(ACTION_EVENT).setPackage(getPackageName());
            populate.accept(event);
            sendBroadcast(event);
        } catch (Exception ignored) { }
    }

    private String readFully(InputStream stream) throws Exception {
        if (stream == null) return "";
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) text.append(line);
        }
        return text.toString();
    }

    private String errorSummary(String body) {
        try {
            JSONObject error = new JSONObject(body).optJSONObject("error");
            return error == null ? body : error.optString("message", body);
        } catch (Exception ignored) {
            return body.length() > 200 ? body.substring(0, 200) : body;
        }
    }

    private String safeMessage(Exception error) {
        String message = error.getMessage();
        return message == null || message.trim().isEmpty() ? "check provider settings and connection." : message;
    }

    private void finishSession() {
        if (serviceStopped) return;
        serviceStopped = true;
        stopListening();
        broadcastState(HudCoreView.State.IDLE);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void stopSession() {
        continuous = false;
        wakeWordMode = false;
        pushToTalkSession = false;
        awaitingWakeCommand = false;
        serviceStopped = true;
        stopListening();
        broadcastState(HudCoreView.State.IDLE);
        try {
            settingsExecutor.execute(() -> {
                AssistantConfig.preferences(getApplicationContext()).edit()
                        .putBoolean(AssistantConfig.CONTINUOUS, false)
                        .putBoolean(AssistantConfig.WAKE_WORD, false)
                        .commit();
                mainHandler.post(this::stopForegroundAndSelf);
            });
        } catch (RuntimeException ignored) {
            stopForegroundAndSelf();
        }
    }

    private void stopForegroundAndSelf() {
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void stopListening() {
        if (restartRunnable != null) mainHandler.removeCallbacks(restartRunnable);
        restoreRecognitionAudio();
        destroySpeechRecognizer();
    }

    private void destroySpeechRecognizer() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(this::destroySpeechRecognizer);
            return;
        }
        startPending = false;
        if (speechRecognizer != null) {
            try {
                speechRecognizer.cancel();
                speechRecognizer.destroy();
            } catch (Exception ignored) { }
            speechRecognizer = null;
        }
        isListening = false;
    }

    @Override
    public void onDestroy() {
        serviceStopped = true;
        stopListening();
        if (voiceEngine != null) voiceEngine.release();
        settingsExecutor.shutdownNow();
        networkExecutor.shutdownNow();
        if (wakeLock != null) {
            try {
                if (wakeLock.isHeld()) wakeLock.release();
            } catch (RuntimeException ignored) { }
            wakeLock = null;
        }
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
