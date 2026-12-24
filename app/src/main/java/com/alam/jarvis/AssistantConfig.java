package com.alam.jarvis;

import android.content.Context;
import android.content.SharedPreferences;

final class AssistantConfig {
    static final String PREFS = "jarvis_settings";
    static final String PROVIDER = "provider";
    static final String BASE_URL = "base_url";
    static final String MODEL = "model";
    static final String LANGUAGE = "language";
    static final String SYSTEM_PROMPT = "system_prompt";
    static final String PITCH = "pitch";
    static final String SPEED = "speed";
    static final String CONTINUOUS = "continuous";
    static final String DEFAULT_PROMPT = "You are JARVIS, a concise, calm mobile assistant. Answer clearly and briefly.";

    private AssistantConfig() { }

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String defaultUrl(int provider) {
        switch (provider) {
            case 0: return "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions";
            case 1: return "https://openrouter.ai/api/v1/chat/completions";
            case 2: return "https://integrate.api.nvidia.com/v1/chat/completions";
            default: return "https://api.openai.com/v1/chat/completions";
        }
    }

    static String defaultModel(int provider) {
        switch (provider) {
            case 0: return "gemini-2.5-flash";
            case 1: return "meta-llama/llama-3.3-70b-instruct";
            case 2: return "meta/llama-3.3-70b-instruct";
            default: return "gpt-4o-mini";
        }
    }
}
