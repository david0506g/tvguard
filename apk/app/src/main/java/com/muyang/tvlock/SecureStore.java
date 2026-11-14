package com.muyang.tvguard;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Encrypts API tokens / HMAC secrets with a non-exportable Android Keystore key. */
public final class SecureStore {
    private static final String KEY_ALIAS = "tvguard_secrets_v1";
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private SecureStore() {
    }

    public static String put(Context context, String alias, String value) {
        if (value == null || value.isEmpty()) {
            Store.sp(context).edit().remove(alias).apply();
            return "";
        }
        try {
            SecretKey key = getOrCreateKey();
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] iv = cipher.getIV();
            byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            String packed = "enc1:" + Base64.encodeToString(iv, Base64.NO_WRAP)
                    + ":" + Base64.encodeToString(encrypted, Base64.NO_WRAP);
            Store.sp(context).edit().putString(alias, packed).apply();
        } catch (Exception e) {
            // Extremely old/broken TV keystores: keep the app usable, but flag it.
            String fallback = "plain:" + Base64.encodeToString(value.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            Store.sp(context).edit().putString(alias, fallback).apply();
        }
        return value;
    }

    public static String get(Context context, String alias, String fallback) {
        String packed = Store.sp(context).getString(alias, "");
        if (packed == null || packed.isEmpty()) {
            return fallback;
        }
        if (packed.startsWith("plain:")) {
            try {
                return new String(Base64.decode(packed.substring(6), Base64.NO_WRAP), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                return fallback;
            }
        }
        if (!packed.startsWith("enc1:")) {
            return packed;
        }
        try {
            String[] pieces = packed.split(":", 3);
            if (pieces.length != 3) {
                return fallback;
            }
            byte[] iv = Base64.decode(pieces[1], Base64.NO_WRAP);
            byte[] encrypted = Base64.decode(pieces[2], Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static SecretKey getOrCreateKey() throws Exception {
        KeyStore store = KeyStore.getInstance(ANDROID_KEYSTORE);
        store.load(null);
        if (store.containsAlias(KEY_ALIAS)) {
            return (SecretKey) store.getKey(KEY_ALIAS, null);
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
        KeyGenParameterSpec.Builder builder = new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true);
        generator.init(builder.build());
        return generator.generateKey();
    }

    @SuppressLint("HardwareIds")
    public static String deviceId(Context context) {
        SharedPreferences sp = Store.sp(context);
        String id = sp.getString(Store.K_DEVICE_ID, "");
        if (id != null && id.length() >= 16) {
            return id;
        }
        String androidId = "";
        try {
            androidId = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ANDROID_ID);
        } catch (Exception ignored) {
        }
        id = "tv-" + (androidId == null || androidId.isEmpty()
                ? CryptoUtil.randomHex(8)
                : CryptoUtil.sha256Hex(androidId + "|" + Build.MODEL).substring(0, 16));
        sp.edit().putString(Store.K_DEVICE_ID, id).apply();
        return id;
    }

    public static String deviceLabel() {
        String manufacturer = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        String model = Build.MODEL == null ? "" : Build.MODEL.trim();
        String label = (manufacturer + " " + model).trim();
        return label.isEmpty() ? "Android TV" : label;
    }

    public static String randomUuid() {
        return UUID.randomUUID().toString();
    }
}
