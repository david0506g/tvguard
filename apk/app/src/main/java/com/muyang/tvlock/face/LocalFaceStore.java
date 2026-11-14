package com.muyang.tvguard.face;

import android.content.Context;
import android.util.Base64;

import com.muyang.tvguard.SecureStore;
import com.muyang.tvguard.Store;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Encrypted, on-device face templates. Only L2-normalized embeddings are stored; no images are
 * kept. Templates are encrypted with Android Keystore (AES-GCM) via SecureStore and excluded from
 * Android backup by android:allowBackup="false".
 */
public final class LocalFaceStore {
    private static final String K_PROFILE = "face_profile_v1_enc";
    private static final String K_ENROLLED_AT = "face_enrolled_at";
    private static final String K_ENGINE = "face_engine_version";
    private static final int MAGIC = 0x54564631; // TVF1
    private static final int FORMAT_VERSION = 1;
    private static final int DIM = 128;
    public static final int MAX_TEMPLATES = 8;
    public static final String ENGINE_VERSION = "mobilefacenet-tflite-v1";

    private LocalFaceStore() {
    }

    public static boolean hasProfile(Context context) {
        return !loadTemplates(context).isEmpty();
    }

    public static int templateCount(Context context) {
        return loadTemplates(context).size();
    }

    public static long enrolledAt(Context context) {
        return Store.sp(context).getLong(K_ENROLLED_AT, 0L);
    }

    public static List<float[]> loadTemplates(Context context) {
        List<float[]> output = new ArrayList<>();
        try {
            String engine = Store.sp(context).getString(K_ENGINE, "");
            if (!ENGINE_VERSION.equals(engine)) {
                return output;
            }
            String packed = SecureStore.get(context, K_PROFILE, "");
            if (packed == null || packed.isEmpty()) {
                return output;
            }
            byte[] blob = Base64.decode(packed, Base64.NO_WRAP);
            ByteBuffer buffer = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN);
            if (buffer.remaining() < 16) {
                return output;
            }
            if (buffer.getInt() != MAGIC || buffer.getInt() != FORMAT_VERSION) {
                return output;
            }
            int count = buffer.getInt();
            int dim = buffer.getInt();
            if (count < 1 || count > MAX_TEMPLATES || dim != DIM) {
                return output;
            }
            if (buffer.remaining() < count * dim * 4) {
                return output;
            }
            for (int i = 0; i < count; i++) {
                float[] embedding = new float[dim];
                double norm = 0;
                for (int j = 0; j < dim; j++) {
                    float value = buffer.getFloat();
                    if (!Float.isFinite(value)) {
                        return new ArrayList<>();
                    }
                    embedding[j] = value;
                    norm += value * value;
                }
                if (norm < 0.9 || norm > 1.1) {
                    return new ArrayList<>();
                }
                output.add(embedding);
            }
            return output;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    public static void saveTemplates(Context context, List<float[]> templates) {
        if (templates == null || templates.isEmpty() || templates.size() > MAX_TEMPLATES) {
            throw new IllegalArgumentException("invalid local face template set");
        }
        int count = templates.size();
        ByteBuffer buffer = ByteBuffer.allocate(16 + count * DIM * 4).order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(MAGIC);
        buffer.putInt(FORMAT_VERSION);
        buffer.putInt(count);
        buffer.putInt(DIM);
        for (float[] template : templates) {
            if (template == null || template.length != DIM) {
                throw new IllegalArgumentException("invalid face template");
            }
            for (float value : template) {
                if (!Float.isFinite(value)) {
                    throw new IllegalArgumentException("non-finite face template");
                }
                buffer.putFloat(value);
            }
        }
        String encoded = Base64.encodeToString(buffer.array(), Base64.NO_WRAP);
        SecureStore.put(context, K_PROFILE, encoded);
        Store.sp(context).edit()
                .putLong(K_ENROLLED_AT, System.currentTimeMillis())
                .putString(K_ENGINE, ENGINE_VERSION)
                .apply();
    }

    public static void deleteProfile(Context context) {
        SecureStore.put(context, K_PROFILE, "");
        Store.sp(context).edit()
                .remove(K_ENROLLED_AT)
                .remove(K_ENGINE)
                .apply();
        Store.setFaceEnabled(context, false);
        Store.setFaceAuto(context, false);
    }

    public static String displayStatus(Context context) {
        int count = templateCount(context);
        if (count == 0) {
            return "未录入";
        }
        return "已录入 · 本地加密模板 " + count + " 个";
    }
}
