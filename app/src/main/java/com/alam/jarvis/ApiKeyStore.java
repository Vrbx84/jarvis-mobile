package com.alam.jarvis;

import android.content.Context;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class ApiKeyStore {
    private static final String STORE = "AndroidKeyStore";
    private static final String ALIAS = "jarvis_provider_api_key";
    private static final String PREF_KEY = "api_key_ciphertext";
    private static final String TTS_PREF_KEY = "tts_api_key_ciphertext";
    private static final int IV_BYTES = 12;

    private ApiKeyStore() { }

    static String read(Context context) throws Exception {
        return read(context, PREF_KEY);
    }

    static String readTts(Context context) throws Exception {
        return read(context, TTS_PREF_KEY);
    }

    private static String read(Context context, String preferenceKey) throws Exception {
        String encoded = AssistantConfig.preferences(context).getString(preferenceKey, "");
        if (encoded.isEmpty()) return "";
        byte[] packed = Base64.decode(encoded, Base64.NO_WRAP);
        if (packed.length <= IV_BYTES) throw new IllegalStateException("Stored API key is invalid.");
        byte[] iv = new byte[IV_BYTES];
        byte[] ciphertext = new byte[packed.length - IV_BYTES];
        System.arraycopy(packed, 0, iv, 0, IV_BYTES);
        System.arraycopy(packed, IV_BYTES, ciphertext, 0, ciphertext.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), new GCMParameterSpec(128, iv));
        return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
    }

    static boolean write(Context context, String value) throws Exception {
        return write(context, PREF_KEY, value);
    }

    static boolean writeTts(Context context, String value) throws Exception {
        return write(context, TTS_PREF_KEY, value);
    }

    private static boolean write(Context context, String preferenceKey, String value) throws Exception {
        if (value.isEmpty()) {
            return AssistantConfig.preferences(context).edit().remove(preferenceKey).commit();
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, secretKey());
        byte[] iv = cipher.getIV();
        byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        byte[] packed = new byte[iv.length + encrypted.length];
        System.arraycopy(iv, 0, packed, 0, iv.length);
        System.arraycopy(encrypted, 0, packed, iv.length, encrypted.length);
        return AssistantConfig.preferences(context).edit()
                .putString(preferenceKey, Base64.encodeToString(packed, Base64.NO_WRAP)).commit();
    }

    private static SecretKey secretKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance(STORE);
        keyStore.load(null);
        java.security.Key existing = keyStore.getKey(ALIAS, null);
        if (existing instanceof SecretKey) return (SecretKey) existing;
        KeyGenerator generator = KeyGenerator.getInstance("AES", STORE);
        generator.init(new android.security.keystore.KeyGenParameterSpec.Builder(ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT
                        | android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }
}
