package com.muyang.tvguard;

import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;

import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** Small, dependency-free crypto helpers used by local authentication and face-template storage. */
public final class CryptoUtil {
    public static final String PBKDF2_SHA256 = "PBKDF2WithHmacSHA256";
    public static final String PBKDF2_SHA1 = "PBKDF2WithHmacSHA1";

    private static final SecureRandom RANDOM = new SecureRandom();

    private CryptoUtil() {
    }

    public static byte[] randomBytes(int length) {
        byte[] out = new byte[length];
        RANDOM.nextBytes(out);
        return out;
    }

    public static String randomHex(int byteCount) {
        return toHex(randomBytes(byteCount));
    }

    public static byte[] pbkdf2(char[] password, byte[] salt, int iterations,
                                int lengthBytes, String algorithm) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, lengthBytes * 8);
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(algorithm);
            return factory.generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
    }

    /** Use SHA-256 when the platform supports it; older TVs fall back to PBKDF2-SHA1. */
    public static String bestPbkdf2Algorithm() {
        try {
            SecretKeyFactory.getInstance(PBKDF2_SHA256);
            return PBKDF2_SHA256;
        } catch (GeneralSecurityException ignored) {
            return PBKDF2_SHA1;
        }
    }

    public static boolean constantTimeEquals(byte[] a, byte[] b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(a, b);
    }

    public static String b64(byte[] data) {
        return Base64.encodeToString(data, Base64.NO_WRAP);
    }

    public static byte[] unb64(String data) {
        if (data == null) {
            return null;
        }
        try {
            return Base64.decode(data, Base64.NO_WRAP);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static String sha256Hex(String value) {
        return sha256Hex(value.getBytes(StandardCharsets.UTF_8));
    }

    public static String sha256Hex(byte[] value) {
        try {
            return toHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (GeneralSecurityException e) {
            return "";
        }
    }

    public static String hmacSha256Hex(String key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return toHex(mac.doFinal(data));
        } catch (GeneralSecurityException e) {
            return "";
        }
    }

    public static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xf, 16));
            sb.append(Character.forDigit(b & 0xf, 16));
        }
        return sb.toString();
    }

    public static byte[] fromHex(String hex) {
        if (hex == null || (hex.length() & 1) != 0) {
            return null;
        }
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                return null;
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }
}
