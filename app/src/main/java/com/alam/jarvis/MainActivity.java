package com.alam.jarvis;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.RecognitionListener;
import android.view.View;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int REQUEST_AUDIO = 44;
    private static final int MAX_TRANSCRIPT_LINES = 120;
    private static final int[] BEEP_STREAMS = {
            AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM, AudioManager.STREAM_MUSIC
    };

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService networkExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ArrayDeque<String> transcriptLines = new ArrayDeque<>();
    private final int[] priorVolumes = new int[BEEP_STREAMS.length];
    private final boolean[] priorMuted = new boolean[BEEP_STREAMS.length];
    private HudCoreView hud;
    private TextView transcript;
    private TextView statusStrip;
    private ScrollView transcriptScroll;
    private Button talkButton;
    private Button continuousButton;
    private Button wakeButton;
    private SpeechRecognizer speechRecognizer;
    private VoiceEngine voiceEngine;
    private boolean continuous;
    private boolean wakeWordMode;
    private boolean awaitingWakeCommand;
    private boolean pushToTalkSession;
    private boolean listening;
    private boolean recognitionActive;
    private boolean activityResumed;
    private boolean cancellationPending;
    private boolean audioSuppressionActive;
    private boolean destroyed;
    private boolean accessibilityEnabled;
    private boolean shizukuAvailable;
    private int languageSelection = 2;
    private BroadcastReceiver batteryReceiver;
    private Runnable restoreAudioRunnable;
    private Runnable restartListeningRunnable;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);
        hud = findViewById(R.id.hudCore);
        transcript = findViewById(R.id.transcript);
        statusStrip = findViewById(R.id.statusStrip);
        transcriptScroll = findViewById(R.id.transcriptScroll);
        talkButton = findViewById(R.id.talkButton);
        continuousButton = findViewById(R.id.continuousButton);
        wakeButton = findViewById(R.id.wakeButton);
        transcriptLines.add("JARVIS: Ready when you are.");

        voiceEngine = new VoiceEngine(this, new VoiceEngine.Listener() {
            @Override
            public void onStateChanged(HudCoreView.State state) {
                setState(state);
            }

            @Override
            public void onPlaybackCompleted() {
                restartListeningAfter(850);
            }
        });

        transcriptScroll.setOnScrollChangeListener((View view, int x, int y, int oldX, int oldY) -> {
            hud.setPaused(true);
            mainHandler.removeCallbacks(resumeHudRunnable);
            mainHandler.postDelayed(resumeHudRunnable, 180);
        });
        talkButton.setOnClickListener(v -> {
            pushToTalkSession = true;
            awaitingWakeCommand = false;
            beginListening();
        });
        findViewById(R.id.settingsButton).setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)));
        findViewById(R.id.accessButton).setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (Exception e) {
                Toast.makeText(this, "Accessibility settings are unavailable", Toast.LENGTH_SHORT).show();
            }
        });
        continuousButton.setOnClickListener(v -> {
            continuous = !continuous;
            continuousButton.setText(continuous ? "CONTINUOUS LISTENING: ON" : "CONTINUOUS LISTENING: OFF");
            persistBooleanSetting(AssistantConfig.CONTINUOUS, continuous);
            if (continuous) beginListening();
            else stopBackgroundListeningIfDisabled();
        });
        wakeButton.setOnClickListener(v -> {
            wakeWordMode = !wakeWordMode;
            awaitingWakeCommand = false;
            updateWakeButton();
            persistBooleanSetting(AssistantConfig.WAKE_WORD, wakeWordMode);
            if (wakeWordMode) beginListening();
            else stopBackgroundListeningIfDisabled();
        });
        Button overdriveButton = findViewById(R.id.sharinganButton);
        overdriveButton.setOnClickListener(v -> {
            boolean enabled = overdriveButton.getText().toString().endsWith("ON");
            hud.setOverdrive(!enabled);
            overdriveButton.setText(!enabled ? "OVERDRIVE: ON" : "OVERDRIVE: OFF");
        });
        Button shizukuButton = findViewById(R.id.shizukuButton);
        shizukuButton.setOnClickListener(v -> openShizuku());

        setupBattery();
        loadPreferences();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_AUDIO);
        }
    }

    private final Runnable resumeHudRunnable = () -> {
        if (!destroyed && hud != null) hud.setPaused(false);
    };

    private void loadPreferences() {
        ioExecutor.execute(() -> {
            android.content.SharedPreferences prefs = AssistantConfig.preferences(getApplicationContext());
            boolean loadedContinuous = prefs.getBoolean(AssistantConfig.CONTINUOUS, false);
            boolean loadedWakeMode = prefs.getBoolean(AssistantConfig.WAKE_WORD, false);
            int loadedLanguage = prefs.getInt(AssistantConfig.LANGUAGE, 2);
            runOnUiThread(() -> {
                if (destroyed) return;
                continuous = loadedContinuous;
                wakeWordMode = loadedWakeMode;
                languageSelection = loadedLanguage;
                continuousButton.setText(continuous ? "CONTINUOUS LISTENING: ON" : "CONTINUOUS LISTENING: OFF");
                updateWakeButton();
                if (continuous || wakeWordMode) beginListening();
            });
        });
    }

    private void persistBooleanSetting(String key, boolean value) {
        try {
            ioExecutor.execute(() -> AssistantConfig.preferences(getApplicationContext())
                    .edit().putBoolean(key, value).commit());
        } catch (RuntimeException e) {
            Toast.makeText(this, "Could not save listening preference.", Toast.LENGTH_SHORT).show();
        }
    }

    private void updateWakeButton() {
        wakeButton.setText(wakeWordMode ? "HEY JARVIS WAKE MODE: ON" : "HEY JARVIS WAKE MODE: OFF");
    }

    private boolean backgroundListeningEnabled() {
        return continuous || wakeWordMode;
    }

    private void stopBackgroundListeningIfDisabled() {
        if (backgroundListeningEnabled()) return;
        awaitingWakeCommand = false;
        pushToTalkSession = false;
        if (speechRecognizer != null && recognitionActive) {
            try {
                speechRecognizer.cancel();
            } catch (Exception ignored) { }
        }
        listening = false;
        recognitionActive = false;
        restoreRecognitionAudio();
        hud.setState(HudCoreView.State.IDLE);
    }

    private void restartListeningAfter(long delayMs) {
        if (!backgroundListeningEnabled() || !activityResumed || destroyed || isFinishing()) return;
        if (restartListeningRunnable != null) mainHandler.removeCallbacks(restartListeningRunnable);
        restartListeningRunnable = () -> {
            if (backgroundListeningEnabled() && activityResumed && !recognitionActive
                    && !cancellationPending && !destroyed && !isFinishing()) {
                beginListening();
            }
        };
        mainHandler.postDelayed(restartListeningRunnable, delayMs);
    }

    private void beginListening() {
        if (recognitionActive || cancellationPending || !activityResumed || destroyed) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_AUDIO);
            return;
        }
        try {
            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                setState(HudCoreView.State.IDLE);
                appendLine("JARVIS", "Speech recognition is not available on this device.");
                return;
            }
            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
                speechRecognizer.setRecognitionListener(new RecognitionListener() {
                    @Override public void onReadyForSpeech(Bundle params) {
                        listening = true;
                        recognitionActive = true;
                        restoreRecognitionAudio();
                        setState(HudCoreView.State.LISTENING);
                    }
                    @Override public void onBeginningOfSpeech() { }
                    @Override public void onRmsChanged(float rmsdB) { }
                    @Override public void onBufferReceived(byte[] buffer) { }
                    @Override public void onEndOfSpeech() {
                        listening = false;
                        restoreRecognitionAudio();
                    }
                    @Override public void onError(int error) {
                        listening = false;
                        recognitionActive = false;
                        restoreRecognitionAudio();
                        if (cancellationPending) {
                            cancellationPending = false;
                            if (backgroundListeningEnabled()) restartListeningAfter(850);
                            return;
                        }
                        if (backgroundListeningEnabled()) {
                            restartListeningAfter(error == SpeechRecognizer.ERROR_NO_MATCH
                                    || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ? 850 : 1200);
                        } else {
                            setState(HudCoreView.State.IDLE);
                        }
                    }
                    @Override public void onResults(Bundle results) {
                        listening = false;
                        recognitionActive = false;
                        restoreRecognitionAudio();
                        if (cancellationPending) {
                            cancellationPending = false;
                            if (backgroundListeningEnabled()) restartListeningAfter(850);
                            return;
                        }
                        ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                        if (matches == null || matches.isEmpty()) {
                            setState(HudCoreView.State.IDLE);
                            restartListeningAfter(850);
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
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, recognitionLanguage());
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            muteBeepStreamsBriefly();
            speechRecognizer.startListening(intent);
            listening = true;
            recognitionActive = true;
            talkButton.setText("◉  LISTENING…");
        } catch (Exception e) {
            listening = false;
            recognitionActive = false;
            restoreRecognitionAudio();
            setState(HudCoreView.State.IDLE);
            appendLine("JARVIS", "Could not start speech recognition.");
            restartListeningAfter(1200);
        }
    }

    private void handleRecognizedSpeech(String recognized) {
        if (wakeWordMode && !pushToTalkSession && !awaitingWakeCommand) {
            String command = extractWakeCommand(recognized);
            if (command == null) {
                setState(HudCoreView.State.IDLE);
                restartListeningAfter(850);
                return;
            }
            if (command.isEmpty()) {
                awaitingWakeCommand = true;
                appendLine("JARVIS", "Go ahead, I'm listening.");
                setState(HudCoreView.State.LISTENING);
                restartListeningAfter(850);
                return;
            }
            handleUserText(command);
            return;
        }
        awaitingWakeCommand = false;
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
        int commandStart = start + prefixLength;
        return recognized.substring(commandStart).replaceFirst("^[\\s,.:;!?-]+", "").trim();
    }

    private void muteBeepStreamsBriefly() {
        if (audioSuppressionActive) return;
        try {
            AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (audio == null) return;
            for (int i = 0; i < BEEP_STREAMS.length; i++) {
                try {
                    priorVolumes[i] = audio.getStreamVolume(BEEP_STREAMS[i]);
                    priorMuted[i] = audio.isStreamMute(BEEP_STREAMS[i]);
                } catch (Exception ignored) {
                    priorVolumes[i] = -1;
                    priorMuted[i] = false;
                }
            }
            audioSuppressionActive = true;
            for (int stream : BEEP_STREAMS) {
                try {
                    audio.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0);
                } catch (Exception ignored) { }
            }
            restoreAudioRunnable = this::restoreRecognitionAudio;
            mainHandler.postDelayed(restoreAudioRunnable, 950);
        } catch (Exception ignored) { }
    }

    private void restoreRecognitionAudio() {
        if (!audioSuppressionActive) return;
        if (restoreAudioRunnable != null) mainHandler.removeCallbacks(restoreAudioRunnable);
        try {
            AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (audio == null) return;
            for (int i = 0; i < BEEP_STREAMS.length; i++) {
                try {
                    audio.adjustStreamVolume(BEEP_STREAMS[i],
                            priorMuted[i] ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
                    if (priorVolumes[i] >= 0) audio.setStreamVolume(BEEP_STREAMS[i], priorVolumes[i], 0);
                } catch (Exception ignored) { }
            }
        } catch (Exception ignored) {
        } finally {
            audioSuppressionActive = false;
            restoreAudioRunnable = null;
        }
    }

    private String recognitionLanguage() {
        return languageSelection == 0 ? "hi-IN" : "en-IN";
    }

    private void handleUserText(String text) {
        pushToTalkSession = false;
        awaitingWakeCommand = false;
        talkButton.setText("◉  PUSH TO TALK");
        appendLine("YOU", text);
        if (runLocalCommand(text)) {
            restartListeningAfter(850);
            return;
        }
        setState(HudCoreView.State.THINKING);
        try {
            networkExecutor.execute(() -> {
                try {
                    String answer = requestAssistant(text);
                    JSONObject tool = parseTool(answer);
                    if (tool != null) {
                        String command = commandFromTool(tool);
                        runOnUiThread(() -> {
                            boolean completed = executePhoneCommand(command);
                            String status = completed ? "Done." : phoneControlFailureMessage();
                            appendLine("JARVIS", status);
                            speak(status);
                        });
                    } else {
                        runOnUiThread(() -> {
                            appendLine("JARVIS", answer);
                            speak(answer);
                        });
                    }
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        setState(HudCoreView.State.IDLE);
                        appendLine("JARVIS", "Request failed: " + safeMessage(e));
                        restartListeningAfter(850);
                    });
                }
            });
        } catch (RuntimeException e) {
            setState(HudCoreView.State.IDLE);
            appendLine("JARVIS", "Assistant is shutting down. Try again.");
        }
    }

    private boolean runLocalCommand(String text) {
        String normalized = text.trim().toLowerCase(Locale.ROOT);
        String scrollCommand = normalizeScrollCommand(text);
        if (!(scrollCommand != null || normalized.equals("back") || normalized.equals("go back") || normalized.equals("home")
                || normalized.equals("go home") || normalized.equals("recents") || normalized.equals("recent apps")
                || normalized.equals("scroll up") || normalized.equals("scroll down")
                || normalized.startsWith("open app ") || normalized.startsWith("tap ")
                || normalized.startsWith("swipe ") || normalized.startsWith("type "))) return false;
        String command = scrollCommand == null ? text : scrollCommand;
        boolean success = executePhoneCommand(command);
        String result = success ? "Phone command completed." : phoneControlFailureMessage();
        appendLine("JARVIS", result);
        if (!success) updateBadges();
        return true;
    }

    private String normalizeScrollCommand(String input) {
        String normalized = input.toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}\\s]", " ")
                .replaceAll("\\s+", " ").trim();
        boolean mentionsScroll = normalized.contains("scroll") || normalized.contains("स्क्रॉल");
        if (!mentionsScroll) return null;
        if (containsAny(normalized, "upar", "upward", "ऊपर", "اوپر")) return "scroll up";
        if (containsAny(normalized, "downward", "down", "neeche", "niche", "nicha", "nature", "नीचे", "नीचें")) {
            return "scroll down";
        }
        return null;
    }

    private boolean containsAny(String text, String... words) {
        for (String word : words) {
            if (text.contains(word)) return true;
        }
        return false;
    }

    private String phoneControlFailureMessage() {
        return accessibilityEnabled
                ? "Accessibility is enabled, but this action could not be completed on the current screen."
                : "Enable JARVIS Accessibility in Android Settings to use phone controls.";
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
            InputStream stream = status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream();
            String body = readFully(stream);
            if (status < 200 || status >= 300) throw new IllegalStateException("Provider HTTP " + status + ": " + errorSummary(body));
            JSONObject json = new JSONObject(body);
            return json.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim();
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

    private void speak(String text) {
        if (voiceEngine == null || text == null || text.isEmpty()) {
            setState(HudCoreView.State.IDLE);
            restartListeningAfter(850);
            return;
        }
        voiceEngine.speak(text);
    }

    private void setState(HudCoreView.State state) {
        runOnUiThread(() -> {
            if (destroyed || hud == null) return;
            hud.setState(state);
            if (!listening && state == HudCoreView.State.IDLE) talkButton.setText("◉  PUSH TO TALK");
        });
    }

    private void appendLine(String speaker, String message) {
        runOnUiThread(() -> {
            if (destroyed || transcript == null) return;
            transcriptLines.addLast(speaker + ": " + message);
            while (transcriptLines.size() > MAX_TRANSCRIPT_LINES) transcriptLines.removeFirst();
            StringBuilder contents = new StringBuilder();
            for (String line : transcriptLines) {
                if (contents.length() > 0) contents.append('\n');
                contents.append(line);
            }
            transcript.setText(contents);
            transcriptScroll.post(() -> transcriptScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    private void setupBattery() {
        batteryReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) { updateStatus(intent); }
        };
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
            Intent sticky = registerReceiver(batteryReceiver, filter);
            updateStatus(sticky);
        } catch (Exception e) {
            updateStatus(null);
        }
    }

    private void updateStatus(Intent battery) {
        int level = battery == null ? -1 : battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = battery == null ? -1 : battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        String batteryText = level >= 0 && scale > 0 ? (level * 100 / scale) + "%" : "--";
        try {
            ioExecutor.execute(() -> {
                String ramText = "--";
                try {
                    ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
                    ((ActivityManager) getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(info);
                    long total = info.totalMem / (1024L * 1024L);
                    long used = (info.totalMem - info.availMem) / (1024L * 1024L);
                    ramText = used + "/" + total + "MB";
                } catch (Exception ignored) { }
                boolean access = isAccessibilityEnabled();
                boolean shizuku = isShizukuAvailable();
                String finalRamText = ramText;
                runOnUiThread(() -> {
                    if (destroyed) return;
                    accessibilityEnabled = access;
                    shizukuAvailable = shizuku;
                    statusStrip.setText("BAT " + batteryText + "   RAM " + finalRamText
                            + "   ACCESS " + (access ? "ON" : "OFF")
                            + "   SHIZUKU " + (shizuku ? "ON" : "OFF"));
                    Button shizukuButton = findViewById(R.id.shizukuButton);
                    shizukuButton.setText("SHIZUKU: " + (shizuku ? "ON" : "OFF"));
                });
            });
        } catch (RuntimeException ignored) { }
    }

    private void updateBadges() {
        try {
            Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            updateStatus(battery);
        } catch (Exception e) {
            updateStatus(null);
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

    private boolean executePhoneCommand(String command) {
        try {
            AutomationService service = AutomationService.getInstance();
            return service != null && service.execute(command);
        } catch (Exception | LinkageError e) {
            return false;
        }
    }

    private boolean isShizukuAvailable() {
        try {
            return rikka.shizuku.Shizuku.pingBinder();
        } catch (Exception | LinkageError e) {
            return false;
        }
    }

    private void openShizuku() {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
            if (launch != null) startActivity(launch);
            else Toast.makeText(this, "Install and start Shizuku to enable its status.", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "Could not open Shizuku.", Toast.LENGTH_SHORT).show();
        }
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
            JSONObject json = new JSONObject(body);
            JSONObject error = json.optJSONObject("error");
            return error == null ? body : error.optString("message", body);
        } catch (Exception ignored) {
            return body.length() > 200 ? body.substring(0, 200) : body;
        }
    }

    private String safeMessage(Exception error) {
        String message = error.getMessage();
        return message == null || message.trim().isEmpty() ? "check your provider settings and connection." : message;
    }

    private void disposeSpeech() {
        restoreRecognitionAudio();
        try {
            if (speechRecognizer != null) {
                speechRecognizer.cancel();
                speechRecognizer.destroy();
                speechRecognizer = null;
            }
        } catch (Exception ignored) { }
        listening = false;
        recognitionActive = false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        destroyed = false;
        activityResumed = true;
        if (hud != null) hud.setPaused(false);
        updateBadges();
        loadPreferences();
    }

    @Override
    protected void onPause() {
        activityResumed = false;
        cancellationPending = speechRecognizer != null && recognitionActive;
        if (speechRecognizer != null && recognitionActive) {
            try {
                speechRecognizer.cancel();
            } catch (Exception ignored) { }
        }
        listening = false;
        recognitionActive = false;
        awaitingWakeCommand = false;
        pushToTalkSession = false;
        restoreRecognitionAudio();
        if (hud != null) hud.setPaused(true);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        mainHandler.removeCallbacksAndMessages(null);
        disposeSpeech();
        try {
            if (batteryReceiver != null) unregisterReceiver(batteryReceiver);
        } catch (Exception ignored) { }
        if (voiceEngine != null) voiceEngine.release();
        ioExecutor.shutdownNow();
        networkExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_AUDIO && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Microphone ready", Toast.LENGTH_SHORT).show();
            if (backgroundListeningEnabled()) beginListening();
        } else if (requestCode == REQUEST_AUDIO) {
            Toast.makeText(this, "Microphone permission is required for voice input", Toast.LENGTH_LONG).show();
        }
    }
}
