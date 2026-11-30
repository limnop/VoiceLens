package com.voicelens;

import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class DeviceSecrets {
    private final String alias;
    private final String ciphertext;
    private final String iv;

    DeviceSecrets(String alias, String ciphertext, String iv) {
        this.alias = alias;
        this.ciphertext = ciphertext;
        this.iv = iv;
    }

    boolean isSaved(SharedPreferences preferences) {
        return preferences.contains(ciphertext);
    }

    void save(SharedPreferences.Editor editor, String value) throws GeneralSecurityException, IOException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey(true));
        editor.putString(ciphertext, Base64.encodeToString(
                cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP));
        editor.putString(iv, Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP));
    }

    String read(SharedPreferences preferences) throws GeneralSecurityException, IOException {
        if (!isSaved(preferences)) return "";
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(false), new GCMParameterSpec(128,
                Base64.decode(preferences.getString(iv, ""), Base64.DEFAULT)));
        byte[] plaintext = cipher.doFinal(Base64.decode(preferences.getString(ciphertext, ""), Base64.DEFAULT));
        return new String(plaintext, StandardCharsets.UTF_8);
    }

    void clear(SharedPreferences.Editor editor) {
        editor.remove(ciphertext).remove(iv);
    }

    private SecretKey encryptionKey(boolean create) throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(alias, null);
        if (existing != null || !create) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }
}
