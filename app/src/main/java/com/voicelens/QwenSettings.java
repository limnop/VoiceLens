package com.voicelens;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Locale;

final class QwenSettings {
    static final String RATE = "speech_rate";
    static final String PITCH = "pitch_rate";
    static final String VOLUME = "volume";
    static final int DEFAULT_RATE = 100;
    static final int DEFAULT_PITCH = 100;
    static final int DEFAULT_VOLUME = 50;
    static final int MIN_RATE = 50;
    static final int MAX_RATE = 200;
    private static final String VOICE = "voice";
    private static final String DEFAULT_VOICE = "Cherry";

    record Voice(String name, float rate, float pitch, int volume) {}

    static final String DEFAULT_HOST = "dashscope.aliyuncs.com";
    private static final String HOST = "host";
    private static final DeviceSecrets CREDENTIAL = new DeviceSecrets(
            "VoiceLens.QwenApiKey", "encrypted_key", "iv");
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

    SharedPreferences preferences() {
        return preferences;
    }

    Voice voice() {
        return new Voice(preferences.getString(VOICE, DEFAULT_VOICE),
                preferences.getInt(RATE, DEFAULT_RATE) / 100f,
                preferences.getInt(PITCH, DEFAULT_PITCH) / 100f,
                preferences.getInt(VOLUME, DEFAULT_VOLUME));
    }

    void setVoice(String name) {
        preferences.edit().putString(VOICE, name).apply();
    }

    String host() {
        return preferences.getString(HOST, DEFAULT_HOST);
    }

    boolean hasKey() {
        return CREDENTIAL.isSaved(preferences);
    }

    void save(String host, String apiKey) throws GeneralSecurityException, IOException {
        SharedPreferences.Editor editor = preferences.edit().putString(HOST, host);
        if (!apiKey.isEmpty()) CREDENTIAL.save(editor, apiKey);
        editor.apply();
    }

    void clearKey() {
        SharedPreferences.Editor editor = preferences.edit();
        CREDENTIAL.clear(editor);
        editor.apply();
    }

    String readKey() throws GeneralSecurityException, IOException {
        return CREDENTIAL.read(preferences);
    }
}
