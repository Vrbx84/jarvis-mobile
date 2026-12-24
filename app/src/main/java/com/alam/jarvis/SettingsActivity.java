package com.alam.jarvis;

import android.app.Activity;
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
import android.widget.TextView;
import android.widget.Toast;

public final class SettingsActivity extends Activity {
    private static final String[] PROVIDERS = {
            "Google Gemini API", "OpenRouter", "NVIDIA NIM", "Custom OpenAI-Compatible Endpoint"
    };
    private static final String[] LANGUAGES = {"Hindi", "Hinglish", "English"};
    private Spinner provider;
    private Spinner language;
    private EditText url;
    private EditText key;
    private EditText model;
    private EditText prompt;
    private SeekBar pitch;
    private SeekBar speed;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().getDecorView().setBackgroundColor(0xFF060B12);
        android.content.SharedPreferences prefs = AssistantConfig.preferences(this);
        ScrollView scroll = new ScrollView(this);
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
        provider.setSelection(prefs.getInt(AssistantConfig.PROVIDER, 0));
        url = edit(form, "Base URL", prefs.getString(AssistantConfig.BASE_URL, AssistantConfig.defaultUrl(provider.getSelectedItemPosition())), false);
        String storedKey;
        try {
            storedKey = ApiKeyStore.read(this);
        } catch (Exception e) {
            storedKey = "";
            Toast.makeText(this, "Saved API key could not be decrypted; enter it again.", Toast.LENGTH_LONG).show();
        }
        key = edit(form, "API Key", storedKey, true);
        model = edit(form, "Model Name", prefs.getString(AssistantConfig.MODEL, AssistantConfig.defaultModel(provider.getSelectedItemPosition())), false);
        language = spinner(form, LANGUAGES);
        language.setSelection(prefs.getInt(AssistantConfig.LANGUAGE, 2));
        prompt = edit(form, "System Prompt", prefs.getString(AssistantConfig.SYSTEM_PROMPT, AssistantConfig.DEFAULT_PROMPT), false);
        prompt.setMinLines(3);

        provider.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            private int previous = -1;
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view, int position, long id) {
                if (previous != -1) {
                    url.setText(AssistantConfig.defaultUrl(position));
                    model.setText(AssistantConfig.defaultModel(position));
                }
                previous = position;
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });

        pitch = seek(form, "Voice pitch", prefs.getInt(AssistantConfig.PITCH, 100));
        speed = seek(form, "Voice speed", prefs.getInt(AssistantConfig.SPEED, 100));
        Button save = new Button(this);
        save.setText("SAVE CONFIGURATION");
        form.addView(save, matchWrap());
        save.setOnClickListener(v -> {
            int selected = provider.getSelectedItemPosition();
            boolean saved = prefs.edit()
                    .putInt(AssistantConfig.PROVIDER, selected)
                    .putString(AssistantConfig.BASE_URL, url.getText().toString().trim())
                    .putString(AssistantConfig.MODEL, model.getText().toString().trim())
                    .putInt(AssistantConfig.LANGUAGE, language.getSelectedItemPosition())
                    .putString(AssistantConfig.SYSTEM_PROMPT, prompt.getText().toString().trim())
                    .putInt(AssistantConfig.PITCH, pitch.getProgress())
                    .putInt(AssistantConfig.SPEED, speed.getProgress())
                    .commit();
            try {
                saved = ApiKeyStore.write(this, key.getText().toString().trim()) && saved;
            } catch (Exception e) {
                saved = false;
            }
            Toast.makeText(this, saved ? "Settings saved on this device" : "Could not save settings", Toast.LENGTH_SHORT).show();
            if (saved) finish();
        });
        setContentView(scroll);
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
        title.setText(label);
        title.setTextColor(0xFFB7CFD4);
        root.addView(title, matchWrap());
        SeekBar bar = new SeekBar(this);
        bar.setMax(200);
        bar.setProgress(Math.max(50, Math.min(150, value)));
        root.addView(bar, matchWrap());
        return bar;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
