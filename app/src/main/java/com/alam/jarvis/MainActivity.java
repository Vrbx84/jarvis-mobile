package com.alam.jarvis;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.BatteryManager;
import android.os.Bundle;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.RecognitionListener;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.View;
import android.widget.Button;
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
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int REQUEST_AUDIO = 44;
    private final ExecutorService networkExecutor = Executors.newSingleThreadExecutor();
    private HudCoreView hud;
    private TextView transcript;
    private TextView statusStrip;
    private Button talkButton;
    private Button continuousButton;
    private SpeechRecognizer speechRecognizer;
    private TextToSpeech textToSpeech;
    private boolean ttsReady;
    private boolean continuous;
    private boolean overdrive;
    private boolean listening;
    private BroadcastReceiver batteryReceiver;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);
        hud = findViewById(R.id.hudCore);
        transcript = findViewById(R.id.transcript);
        statusStrip = findViewById(R.id.statusStrip);
        talkButton = findViewById(R.id.talkButton);
        continuousButton = findViewById(R.id.continuousButton);
        continuous = AssistantConfig.preferences(this).getBoolean(AssistantConfig.CONTINUOUS, false);

        textToSpeech = new TextToSpeech(this, result -> {
            ttsReady = result == TextToSpeech.SUCCESS;
            if (ttsReady) applyVoiceSettings();
        });
        textToSpeech.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String utteranceId) { }
            @Override public void onDone(String utteranceId) {
                setState(HudCoreView.State.IDLE);
                restartContinuousListening();
            }
            @Override public void onError(String utteranceId) {
                setState(HudCoreView.State.IDLE);
                restartContinuousListening();
            }
        });
        if (continuous) continuousButton.setText("CONTINUOUS LISTENING: ON");
        talkButton.setOnClickListener(v -> beginListening());
        findViewById(R.id.settingsButton).setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        findViewById(R.id.accessButton).setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (Exception e) {
                Toast.makeText(this, "Accessibility settings are unavailable", Toast.LENGTH_SHORT).show();
            }
        });
        continuousButton.setOnClickListener(v -> {
            continuous = !continuous;
            AssistantConfig.preferences(this).edit().putBoolean(AssistantConfig.CONTINUOUS, continuous).apply();
            continuousButton.setText(continuous ? "CONTINUOUS LISTENING: ON" : "CONTINUOUS LISTENING: OFF");
            if (continuous && !listening) beginListening();
            else if (!continuous && listening && speechRecognizer != null) {
                try { speechRecognizer.cancel(); } catch (Exception ignored) { }
            }
        });
        Button overdriveButton = findViewById(R.id.sharinganButton);
        overdriveButton.setOnClickListener(v -> {
            overdrive = !overdrive;
            hud.setOverdrive(overdrive);
            overdriveButton.setText(overdrive ? "OVERDRIVE: ON" : "OVERDRIVE: OFF");
        });
        Button shizukuButton = findViewById(R.id.shizukuButton);
        shizukuButton.setOnClickListener(v -> openShizuku());
        updateBadges();
        setupBattery();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_AUDIO);
        } else if (continuous) {
            new android.os.Handler(getMainLooper()).post(this::beginListening);
        }

    }

    private void restartContinuousListening() {
        if (continuous && !isFinishing()) {
            new android.os.Handler(getMainLooper()).postDelayed(() -> {
                if (continuous && !listening && !isFinishing()) beginListening();
            }, 500);
        }
    }

    private void beginListening() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_AUDIO);
            return;
        }
        try {
            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                speak("Speech recognition is not available on this device.");
                return;
            }
            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
                speechRecognizer.setRecognitionListener(new RecognitionListener() {
                    @Override public void onReadyForSpeech(Bundle params) {
                        listening = true;
                        setState(HudCoreView.State.LISTENING);
                    }
                    @Override public void onBeginningOfSpeech() { }
                    @Override public void onRmsChanged(float rmsdB) { }
                    @Override public void onBufferReceived(byte[] buffer) { }
                    @Override public void onEndOfSpeech() { listening = false; }
                    @Override public void onError(int error) {
                        listening = false;
                        setState(HudCoreView.State.IDLE);
                        if (continuous) transcript.append("\nJARVIS: Listening stopped. Tap the mic to retry.");
                    }
                    @Override public void onResults(Bundle results) {
                        listening = false;
                        ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                        if (matches != null && !matches.isEmpty()) handleUserText(matches.get(0));
                        else restartContinuousListening();
                    }
                    @Override public void onPartialResults(Bundle partialResults) { }
                    @Override public void onEvent(int eventType, Bundle params) { }
                });
            }
            String languageTag = recognitionLanguage();
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            speechRecognizer.startListening(intent);
            talkButton.setText("◉  LISTENING…");
        } catch (Exception e) {
            setState(HudCoreView.State.IDLE);
            appendLine("JARVIS", "Could not start speech recognition.");
        }
    }

    private String recognitionLanguage() {
        int language = AssistantConfig.preferences(this).getInt(AssistantConfig.LANGUAGE, 2);
        return language == 0 ? "hi-IN" : "en-IN";
    }

    private void handleUserText(String text) {
        talkButton.setText("◉  PUSH TO TALK");
        appendLine("YOU", text);
        if (runLocalCommand(text)) {
            restartContinuousListening();
            return;
        }
        setState(HudCoreView.State.THINKING);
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
                    restartContinuousListening();
                });
            }
        });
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
        return isAccessibilityEnabled()
                ? "Accessibility is enabled, but this action could not be completed on the current screen."
                : "Enable JARVIS Accessibility in Android Settings to use phone controls.";
    }

    private String requestAssistant(String userText) throws Exception {
        android.content.SharedPreferences prefs = AssistantConfig.preferences(this);
        String endpoint = prefs.getString(AssistantConfig.BASE_URL, AssistantConfig.defaultUrl(0)).trim();
        String apiKey = ApiKeyStore.read(this).trim();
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
        try {
            if (ttsReady && textToSpeech != null && !text.isEmpty()) {
                setState(HudCoreView.State.SPEAKING);
                textToSpeech.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_reply");
            } else {
                setState(HudCoreView.State.IDLE);
                restartContinuousListening();
            }
        } catch (Exception e) {
            setState(HudCoreView.State.IDLE);
        }
    }

    private void applyVoiceSettings() {
        try {
            android.content.SharedPreferences prefs = AssistantConfig.preferences(this);
            textToSpeech.setPitch(prefs.getInt(AssistantConfig.PITCH, 100) / 100f);
            textToSpeech.setSpeechRate(prefs.getInt(AssistantConfig.SPEED, 100) / 100f);
            int language = prefs.getInt(AssistantConfig.LANGUAGE, 2);
            textToSpeech.setLanguage(language == 0 ? new Locale("hi", "IN") : new Locale("en", "IN"));
        } catch (Exception ignored) { }
    }

    private void setState(HudCoreView.State state) {
        runOnUiThread(() -> {
            hud.setState(state);
            if (!listening && state == HudCoreView.State.IDLE) talkButton.setText("◉  PUSH TO TALK");
        });
    }

    private void appendLine(String speaker, String message) {
        runOnUiThread(() -> {
            transcript.append("\n" + speaker + ": " + message);
            View scroll = findViewById(R.id.transcriptScroll);
            if (scroll instanceof android.widget.ScrollView) ((android.widget.ScrollView) scroll).post(() -> ((android.widget.ScrollView) scroll).fullScroll(View.FOCUS_DOWN));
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
        String ramText = "--";
        try {
            ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
            ((ActivityManager) getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(info);
            long total = info.totalMem / (1024L * 1024L);
            long used = (info.totalMem - info.availMem) / (1024L * 1024L);
            ramText = used + "/" + total + "MB";
        } catch (Exception ignored) { }
        boolean shizukuAvailable = isShizukuAvailable();
        statusStrip.setText("BAT " + batteryText + "   RAM " + ramText
                + "   ACCESS " + (isAccessibilityEnabled() ? "ON" : "OFF")
                + "   SHIZUKU " + (shizukuAvailable ? "ON" : "OFF"));
        Button shizuku = findViewById(R.id.shizukuButton);
        shizuku.setText("SHIZUKU: " + (shizukuAvailable ? "ON" : "OFF"));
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
        try {
            if (speechRecognizer != null) {
                speechRecognizer.cancel();
                speechRecognizer.destroy();
                speechRecognizer = null;
            }
        } catch (Exception ignored) { }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateBadges();
        applyVoiceSettings();
    }

    @Override
    protected void onDestroy() {
        disposeSpeech();
        try {
            if (batteryReceiver != null) unregisterReceiver(batteryReceiver);
        } catch (Exception ignored) { }
        try {
            if (textToSpeech != null) {
                textToSpeech.stop();
                textToSpeech.shutdown();
            }
        } catch (Exception ignored) { }
        networkExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_AUDIO && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Microphone ready", Toast.LENGTH_SHORT).show();
            if (continuous) beginListening();
        } else if (requestCode == REQUEST_AUDIO) {
            Toast.makeText(this, "Microphone permission is required for voice input", Toast.LENGTH_LONG).show();
        }
    }
}
