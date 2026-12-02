package com.muyang.tvguard;

import org.json.JSONObject;

import java.io.Serializable;
import java.security.GeneralSecurityException;

/** A salted PBKDF2 verifier. The plaintext PIN is never stored. */
public final class PinSpec implements Serializable {
    public static final int DEFAULT_ITERATIONS = 120_000;
    public static final int DEFAULT_LENGTH = 6;

    public final String algorithm;
    public final int iterations;
    public final String saltB64;
    public final String hashB64;
    public final int length;

    public PinSpec(String algorithm, int iterations, String saltB64, String hashB64, int length) {
        this.algorithm = algorithm;
        this.iterations = iterations;
        this.saltB64 = saltB64;
        this.hashB64 = hashB64;
        this.length = length;
    }

    public boolean isWellFormed() {
        byte[] salt = CryptoUtil.unb64(saltB64);
        byte[] hash = CryptoUtil.unb64(hashB64);
        return algorithm != null
                && (algorithm.equals(CryptoUtil.PBKDF2_SHA256)
                || algorithm.equals(CryptoUtil.PBKDF2_SHA1))
                && iterations >= 10_000 && iterations <= 1_000_000
                && salt != null && salt.length >= 8 && salt.length <= 64
                && hash != null && hash.length >= 16 && hash.length <= 64
                && length >= 4 && length <= 8;
    }

    public boolean verify(String pin) {
        if (pin == null || pin.length() != length || !isWellFormed()) {
            return false;
        }
        byte[] salt = CryptoUtil.unb64(saltB64);
        byte[] expected = CryptoUtil.unb64(hashB64);
        try {
            byte[] actual = CryptoUtil.pbkdf2(pin.toCharArray(), salt, iterations, expected.length, algorithm);
            return CryptoUtil.constantTimeEquals(expected, actual);
        } catch (GeneralSecurityException | RuntimeException e) {
            return false;
        }
    }

    public JSONObject toJson() throws Exception {
        JSONObject out = new JSONObject();
        out.put("algorithm", algorithm);
        out.put("iterations", iterations);
        out.put("salt", saltB64);
        out.put("hash", hashB64);
        out.put("length", length);
        return out;
    }

    public static PinSpec fromJson(JSONObject obj) {
        if (obj == null) {
            return null;
        }
        String algorithm = obj.optString("algorithm", CryptoUtil.PBKDF2_SHA256);
        int iterations = obj.optInt("iterations", DEFAULT_ITERATIONS);
        String salt = obj.optString("salt", "");
        String hash = obj.optString("hash", "");
        int length = obj.optInt("length", DEFAULT_LENGTH);
        PinSpec spec = new PinSpec(algorithm, iterations, salt, hash, length);
        return spec.isWellFormed() ? spec : null;
    }

    public static PinSpec create(String pin) throws GeneralSecurityException {
        String algorithm = CryptoUtil.bestPbkdf2Algorithm();
        byte[] salt = CryptoUtil.randomBytes(16);
        byte[] hash = CryptoUtil.pbkdf2(pin.toCharArray(), salt, DEFAULT_ITERATIONS, 32, algorithm);
        return new PinSpec(algorithm, DEFAULT_ITERATIONS, CryptoUtil.b64(salt), CryptoUtil.b64(hash), pin.length());
    }
}
