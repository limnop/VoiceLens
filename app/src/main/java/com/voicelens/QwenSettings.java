package com.voicelens;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class QwenSettings {
    static final String DEFAULT_HOST = "dashscope.aliyuncs.com";
    private static final String HOST = "host";
    private static final String KEY = "encrypted_key";
    private static final String IV = "iv";
    private static final String ALIAS = "VoiceLens.QwenApiKey";
    private final SharedPreferences preferences;

    QwenSettings(Context context) {
        preferences = context.getSharedPreferences("qwen_settings", Context.MODE_PRIVATE);
    }

    static String normalizeHost(String value) {
        String host = value.trim().toLowerCase(Locale.ROOT);
        if (host.equals(DEFAULT_HOST) || host.equals("dashscope-intl.aliyuncs.com")
                || host.matches("ws-[a-z0-9][a-z0-9-]*\\.(cn-beijing|ap-southeast-1)\\.maas\\.aliyuncs\\.com")) {
            return host;
        }
        throw new IllegalArgumentException("Expected a DashScope API host");
    }

    static boolean isValidKey(String key) {
        return key.matches("[!-~]+");
    }

    String host() {
        return preferences.getString(HOST, DEFAULT_HOST);
    }

    boolean hasKey() {
        return preferences.contains(KEY);
    }

    void save(String host, String apiKey) throws GeneralSecurityException, IOException {
        SharedPreferences.Editor editor = preferences.edit().putString(HOST, host);
        if (!apiKey.isEmpty()) {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, encryptionKey(true));
            editor.putString(KEY, Base64.encodeToString(
                    cipher.doFinal(apiKey.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP));
            editor.putString(IV, Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP));
        }
        editor.apply();
    }

    void clearKey() {
        preferences.edit().remove(KEY).remove(IV).apply();
    }

    String readKey() throws GeneralSecurityException, IOException {
        if (!hasKey()) return "";
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(false), new GCMParameterSpec(128,
                Base64.decode(preferences.getString(IV, ""), Base64.DEFAULT)));
        byte[] plaintext = cipher.doFinal(Base64.decode(preferences.getString(KEY, ""), Base64.DEFAULT));
        return new String(plaintext, StandardCharsets.UTF_8);
    }

    private SecretKey encryptionKey(boolean create) throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(ALIAS, null);
        if (existing != null || !create) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }
}
