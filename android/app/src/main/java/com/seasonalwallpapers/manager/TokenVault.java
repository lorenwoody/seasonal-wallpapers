package com.seasonalwallpapers.manager;

import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class TokenVault {
    static final String PREF_KEY = "wallpaper_github_token";
    private static final String ALIAS = PREF_KEY;
    private static final String TRANSFORM = "AES/GCM/NoPadding";

    private static SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(ALIAS, null);
        if (existing != null) return existing;

        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }

    static void save(SharedPreferences prefs, String token) throws Exception {
        if (token.isEmpty()) {
            prefs.edit().remove(ALIAS).apply();
            return;
        }
        Cipher cipher = Cipher.getInstance(TRANSFORM);
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] iv = cipher.getIV();
        byte[] data = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
        byte[] packageBytes = ByteBuffer.allocate(1 + iv.length + data.length)
                .put((byte) iv.length).put(iv).put(data).array();
        prefs.edit().putString(ALIAS, Base64.encodeToString(packageBytes, Base64.NO_WRAP)).apply();
    }

    static String read(SharedPreferences prefs) throws Exception {
        String encoded = prefs.getString(ALIAS, "");
        if (encoded.isEmpty()) return "";
        ByteBuffer buffer = ByteBuffer.wrap(Base64.decode(encoded, Base64.DEFAULT));
        byte[] iv = new byte[Byte.toUnsignedInt(buffer.get())];
        buffer.get(iv);
        byte[] data = new byte[buffer.remaining()];
        buffer.get(data);
        Cipher cipher = Cipher.getInstance(TRANSFORM);
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
        return new String(cipher.doFinal(data), StandardCharsets.UTF_8);
    }
}
