package com.alam.jarvis;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class SettingsActivity extends Activity {
    private static final String[] PROVIDERS = {
            "Google Gemini API", "OpenRouter", "NVIDIA NIM", "Custom OpenAI-Compatible Endpoint"
    };
    private static final String[] LANGUAGES = {"Hindi", "Hinglish", "English"};
    private static final String[] VOICE_PROVIDERS = {
            "Android Default (Offline TTS)", "ElevenLabs API (Natural AI Voice)", "OpenAI-Compatible TTS API"
    };

    private final ExecutorService settingsExecutor = Executors.newSingleThreadExecutor();
    private Spinner provider;
    private Spinner language;
    private Spinner voiceProvider;
    private EditText url;
    private EditText key;
    private EditText model;
    private EditText prompt;
    private EditText ttsUrl;
    private EditText ttsKey;
    private EditText voiceName;
    private SeekBar pitch;
    private SeekBar speed;
    private Switch wakeMode;
    private Button saveButton;
    private boolean settingsLoaded;
    private int previousProvider = -1;
    private int previousVoiceProvider = -1;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().getDecorView().setBackgroundColor(0xFF060B12);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        form.setPadding(pad, pad, pad, pad);
        scroll.addView(form);

        TextView heading = new TextView(this);
        heading.setText("ASSISTANT CONFIGURATION");
        heading.setTextColor(0xFF61F4E2);
        heading.setTextSize(20);
        form.addView(heading, matchWrap());

        provider = spinner(form, PROVIDERS);
        url = edit(form, "AI Provider Base URL", AssistantConfig.defaultUrl(0), false);
        key = edit(form, "AI Provider API Key", "", true);
        model = edit(form, "Model Name", AssistantConfig.defaultModel(0), false);
        language = spinner(form, LANGUAGES);
        prompt = edit(form, "System Prompt", AssistantConfig.DEFAULT_PROMPT, false);
        prompt.setMinLines(3);

        TextView voiceHeading = new TextView(this);
        voiceHeading.setText("NATURAL VOICE");
        voiceHeading.setTextColor(0xFF61F4E2);
        voiceHeading.setTextSize(18);
        voiceHeading.setPadding(0, dp(18), 0, dp(6));
        form.addView(voiceHeading, matchWrap());

        voiceProvider = spinner(form, VOICE_PROVIDERS);
        ttsUrl = edit(form, "TTS Base URL", AssistantConfig.defaultTtsUrl(1), false);
        ttsKey = edit(form, "TTS API Key", "", true);
        voiceName = edit(form, "Voice ID / Name", AssistantConfig.defaultTtsVoice(1), false);
        pitch = seek(form, "Voice pitch", 100);
        speed = seek(form, "Voice speed", 100);
        wakeMode = new Switch(this);
        wakeMode.setText("Hands-Free Wake Mode (Hey Jarvis)");
        wakeMode.setTextColor(0xFFE5FFFF);
        form.addView(wakeMode, matchWrap());

        provider.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view, int position, long id) {
                if (settingsLoaded && previousProvider != position) {
                    url.setText(AssistantConfig.defaultUrl(position));
                    model.setText(AssistantConfig.defaultModel(position));
                }
                previousProvider = position;
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        voiceProvider.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view, int position, long id) {
                if (settingsLoaded && previousVoiceProvider != position && position != 0) {
                    ttsUrl.setText(AssistantConfig.defaultTtsUrl(position));
                    voiceName.setText(AssistantConfig.defaultTtsVoice(position));
                }
                previousVoiceProvider = position;
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });

        saveButton = new Button(this);
        saveButton.setText("SAVE CONFIGURATION");
        saveButton.setEnabled(false);
        form.addView(saveButton, matchWrap());
        saveButton.setOnClickListener(v -> saveSettings());
        setContentView(scroll);
        loadSettings();
    }

    private void loadSettings() {
        settingsExecutor.execute(() -> {
            SharedPreferences prefs = AssistantConfig.preferences(getApplicationContext());
            SettingsSnapshot loaded = new SettingsSnapshot();
            loaded.provider = prefs.getInt(AssistantConfig.PROVIDER, 0);
            loaded.url = prefs.getString(AssistantConfig.BASE_URL, AssistantConfig.defaultUrl(loaded.provider));
            loaded.model = prefs.getString(AssistantConfig.MODEL, AssistantConfig.defaultModel(loaded.provider));
            loaded.language = prefs.getInt(AssistantConfig.LANGUAGE, 2);
            loaded.prompt = prefs.getString(AssistantConfig.SYSTEM_PROMPT, AssistantConfig.DEFAULT_PROMPT);
            loaded.pitch = prefs.getInt(AssistantConfig.PITCH, 100);
            loaded.speed = prefs.getInt(AssistantConfig.SPEED, 100);
            loaded.wakeMode = prefs.getBoolean(AssistantConfig.WAKE_WORD, false);
            loaded.voiceProvider = prefs.getInt(AssistantConfig.TTS_PROVIDER, 0);
            loaded.ttsUrl = prefs.getString(AssistantConfig.TTS_BASE_URL,
                    AssistantConfig.defaultTtsUrl(loaded.voiceProvider == 0 ? 1 : loaded.voiceProvider));
            loaded.voice = prefs.getString(AssistantConfig.TTS_VOICE,
                    AssistantConfig.defaultTtsVoice(loaded.voiceProvider == 0 ? 1 : loaded.voiceProvider));
            try {
                loaded.key = ApiKeyStore.read(getApplicationContext());
            } catch (Exception e) {
                loaded.key = "";
                loaded.error = "Saved AI key could not be decrypted.";
            }
            try {
                loaded.ttsKey = ApiKeyStore.readTts(getApplicationContext());
            } catch (Exception e) {
                loaded.ttsKey = "";
                loaded.error = "Saved TTS key could not be decrypted.";
            }
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) applySettings(loaded);
            });
        });
    }

    private void applySettings(SettingsSnapshot loaded) {
        int selectedProvider = clamp(loaded.provider, 0, PROVIDERS.length - 1);
        int selectedVoiceProvider = clamp(loaded.voiceProvider, 0, VOICE_PROVIDERS.length - 1);
        provider.setSelection(selectedProvider);
        previousProvider = selectedProvider;
        url.setText(loaded.url);
        key.setText(loaded.key);
        model.setText(loaded.model);
        language.setSelection(clamp(loaded.language, 0, LANGUAGES.length - 1));
        prompt.setText(loaded.prompt);
        pitch.setProgress(clamp(loaded.pitch, 50, 200) - 50);
        speed.setProgress(clamp(loaded.speed, 50, 200) - 50);
        wakeMode.setChecked(loaded.wakeMode);
        voiceProvider.setSelection(selectedVoiceProvider);
        previousVoiceProvider = selectedVoiceProvider;
        ttsUrl.setText(loaded.ttsUrl);
        ttsKey.setText(loaded.ttsKey);
        voiceName.setText(loaded.voice);
        settingsLoaded = true;
        saveButton.setEnabled(true);
        if (loaded.error != null) Toast.makeText(this, loaded.error + " Please enter it again.", Toast.LENGTH_LONG).show();
    }

    private void saveSettings() {
        SettingsSnapshot values = new SettingsSnapshot();
        values.provider = provider.getSelectedItemPosition();
        values.url = url.getText().toString().trim();
        values.key = key.getText().toString().trim();
        values.model = model.getText().toString().trim();
        values.language = language.getSelectedItemPosition();
        values.prompt = prompt.getText().toString().trim();
        values.pitch = pitch.getProgress() + 50;
        values.speed = speed.getProgress() + 50;
        values.wakeMode = wakeMode.isChecked();
        values.voiceProvider = voiceProvider.getSelectedItemPosition();
        values.ttsUrl = ttsUrl.getText().toString().trim();
        values.ttsKey = ttsKey.getText().toString().trim();
        values.voice = voiceName.getText().toString().trim();
        saveButton.setEnabled(false);
        settingsExecutor.execute(() -> {
            SharedPreferences prefs = AssistantConfig.preferences(getApplicationContext());
            boolean saved = prefs.edit()
                    .putInt(AssistantConfig.PROVIDER, values.provider)
                    .putString(AssistantConfig.BASE_URL, values.url)
                    .putString(AssistantConfig.MODEL, values.model)
                    .putInt(AssistantConfig.LANGUAGE, values.language)
                    .putString(AssistantConfig.SYSTEM_PROMPT, values.prompt)
                    .putInt(AssistantConfig.PITCH, values.pitch)
                    .putInt(AssistantConfig.SPEED, values.speed)
                    .putBoolean(AssistantConfig.WAKE_WORD, values.wakeMode)
                    .putInt(AssistantConfig.TTS_PROVIDER, values.voiceProvider)
                    .putString(AssistantConfig.TTS_BASE_URL, values.ttsUrl)
                    .putString(AssistantConfig.TTS_VOICE, values.voice)
                    .commit();
            try {
                saved = ApiKeyStore.write(getApplicationContext(), values.key) && saved;
                saved = ApiKeyStore.writeTts(getApplicationContext(), values.ttsKey) && saved;
            } catch (Exception e) {
                saved = false;
            }
            boolean result = saved;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                Toast.makeText(this, result ? "Settings saved on this device" : "Could not save settings", Toast.LENGTH_SHORT).show();
                if (result) finish();
                else saveButton.setEnabled(true);
            });
        });
    }

    private Spinner spinner(LinearLayout root, String[] choices) {
        Spinner spinner = new Spinner(this);
        spinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, choices));
        root.addView(spinner, matchWrap());
        return spinner;
    }

    private EditText edit(LinearLayout root, String label, String value, boolean password) {
        TextView title = new TextView(this);
        title.setText(label);
        title.setTextColor(0xFFB7CFD4);
        root.addView(title, matchWrap());
        EditText input = new EditText(this);
        input.setSingleLine(!label.equals("System Prompt"));
        input.setTextColor(0xFFE5FFFF);
        input.setHintTextColor(0xFF72919A);
        input.setHint(label);
        input.setText(value);
        if (password) input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        root.addView(input, matchWrap());
        return input;
    }

    private SeekBar seek(LinearLayout root, String label, int value) {
        TextView title = new TextView(this);
        title.setTextColor(0xFFB7CFD4);
        root.addView(title, matchWrap());
        SeekBar bar = new SeekBar(this);
        bar.setMax(150);
        bar.setProgress(clamp(value, 50, 200) - 50);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                title.setText(label + ": " + String.format(java.util.Locale.ROOT, "%.1fx", (progress + 50) / 100f));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        title.setText(label + ": " + String.format(java.util.Locale.ROOT, "%.1fx", value / 100f));
        root.addView(bar, matchWrap());
        return bar;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onDestroy() {
        settingsExecutor.shutdownNow();
        super.onDestroy();
    }

    private static final class SettingsSnapshot {
        int provider;
        String url;
        String key;
        String model;
        int language;
        String prompt;
        int pitch;
        int speed;
        boolean wakeMode;
        int voiceProvider;
        String ttsUrl;
        String ttsKey;
        String voice;
        String error;
    }
}
