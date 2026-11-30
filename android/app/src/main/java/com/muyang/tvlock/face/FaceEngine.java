package com.muyang.tvguard.face;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Build;
import android.util.Log;

import org.tensorflow.lite.Interpreter;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Fully local MobileFaceNet inference. Input is an aligned 112x112 face crop; output is a
 * normalized 128-D embedding. The model has two identical 1x3x112x112 inputs and produces
 * two embeddings; we feed the same crop to both branches and use the first row.
 *
 * No image, embedding, or score is ever logged, saved as an image, or sent over the network.
 */
public final class FaceEngine {
    private static final String TAG = "TVGuardFaceEngine";
    private static final String MODEL_ASSET = "mobile_facenet.tflite";
    private static final int INPUT_SIZE = 112;
    private static final int EMBEDDING_SIZE = 128;

    public static final float MATCH_THRESHOLD = 0.40f;
    public static final float HIGH_CONFIDENCE_THRESHOLD = 0.60f;
    public static final float ENROLL_MIN_PAIRWISE = 0.22f;
    public static final int REQUIRED_MATCH_FRAMES = 2;
    public static final int ENROLL_TEMPLATES = 5;

    private static volatile FaceEngine instance;

    private final Interpreter interpreter;
    private final boolean nchw;
    private final float[] inputBuffer;
    private final ByteBuffer inputByteBuffer;
    private final float[][] outputBuffer;

    private FaceEngine(Context context) throws Exception {
        Context app = context.getApplicationContext();
        byte[] model = readAsset(app, MODEL_ASSET);
        ByteBuffer modelBuffer = ByteBuffer.allocateDirect(model.length).order(ByteOrder.nativeOrder());
        modelBuffer.put(model);
        modelBuffer.rewind();
        if (modelBuffer.remaining() != model.length) {
            throw new IllegalStateException("model buffer allocation failed");
        }
        Interpreter.Options options = new Interpreter.Options();
        options.setNumThreads(Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 1)));
        options.setUseXNNPACK(false);
        interpreter = new Interpreter(modelBuffer, options);
        int[] shape = interpreter.getInputTensor(0).shape();
        if (shape.length != 4) {
            throw new IllegalStateException("unexpected model input rank " + shape.length);
        }
        if (shape[1] == 3 && shape[2] == INPUT_SIZE && shape[3] == INPUT_SIZE) {
            nchw = true;
        } else if (shape[3] == 3 && shape[1] == INPUT_SIZE && shape[2] == INPUT_SIZE) {
            nchw = false;
        } else {
            throw new IllegalStateException("unexpected model input shape");
        }
        int[] outputShape = interpreter.getOutputTensor(0).shape();
        if (outputShape.length != 2 || outputShape[1] < EMBEDDING_SIZE) {
            throw new IllegalStateException("unexpected model output shape");
        }
        int rows = Math.max(1, outputShape[0]);
        int cols = outputShape[1];
        inputBuffer = new float[INPUT_SIZE * INPUT_SIZE * 3];
        inputByteBuffer = ByteBuffer.allocateDirect(inputBuffer.length * 4)
                .order(ByteOrder.nativeOrder());
        outputBuffer = new float[rows][cols];
        Log.i(TAG, "Model inputs=" + interpreter.getInputTensorCount()
                + " shape0=" + java.util.Arrays.toString(shape)
                + " outputs=" + interpreter.getOutputTensorCount()
                + " outputShape=" + java.util.Arrays.toString(outputShape));
    }

    public static FaceEngine get(Context context) throws Exception {
        FaceEngine local = instance;
        if (local == null) {
            synchronized (FaceEngine.class) {
                local = instance;
                if (local == null) {
                    local = new FaceEngine(context);
                    instance = local;
                    Log.i(TAG, "Local face model loaded; NCHW=" + local.nchw);
                }
            }
        }
        return local;
    }

    /**
     * @param face a tightly aligned 112x112 face crop, RGB, upright
     * @return L2-normalized 128-D embedding
     */
    public synchronized float[] embed(Bitmap face) {
        if (face == null || face.getWidth() != INPUT_SIZE || face.getHeight() != INPUT_SIZE) {
            throw new IllegalArgumentException("face crop must be 112x112");
        }
        int[] pixels = new int[INPUT_SIZE * INPUT_SIZE];
        face.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE);
        int rIndex = 0;
        for (int y = 0; y < INPUT_SIZE; y++) {
            for (int x = 0; x < INPUT_SIZE; x++) {
                int pixel = pixels[rIndex++];
                float r = ((pixel >> 16) & 0xff) / 255f;
                float g = ((pixel >> 8) & 0xff) / 255f;
                float b = (pixel & 0xff) / 255f;
                if (nchw) {
                    inputBuffer[rIndex - 1] = r;
                    inputBuffer[INPUT_SIZE * INPUT_SIZE + y * INPUT_SIZE + x] = g;
                    inputBuffer[2 * INPUT_SIZE * INPUT_SIZE + y * INPUT_SIZE + x] = b;
                } else {
                    int base = (y * INPUT_SIZE + x) * 3;
                    inputBuffer[base] = r;
                    inputBuffer[base + 1] = g;
                    inputBuffer[base + 2] = b;
                }
            }
        }
        // The exported two-image verification graph has img1 and img2. Feed one crop to both
        // inputs and use row 0; this keeps storage limited to embeddings, not face images.
        inputByteBuffer.rewind();
        for (float value : inputBuffer) {
            inputByteBuffer.putFloat(value);
        }
        inputByteBuffer.rewind();
        Object[] inputs = new Object[]{inputByteBuffer, inputByteBuffer};
        Map<Integer, Object> outputs = new HashMap<>();
        outputs.put(0, outputBuffer);
        interpreter.runForMultipleInputsOutputs(inputs, outputs);
        float[] embedding = new float[EMBEDDING_SIZE];
        System.arraycopy(outputBuffer[0], 0, embedding, 0, EMBEDDING_SIZE);
        normalize(embedding);
        return embedding;
    }

    public static float cosine(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length) {
            return -1f;
        }
        float dot = 0f;
        float na = 0f;
        float nb = 0f;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        if (na <= 0f || nb <= 0f) {
            return -1f;
        }
        return (float) (dot / Math.sqrt(na * nb));
    }

    public static float bestScore(float[] probe, List<float[]> templates) {
        if (probe == null || templates == null || templates.isEmpty()) {
            return -1f;
        }
        float best = -1f;
        for (float[] template : templates) {
            best = Math.max(best, cosine(probe, template));
        }
        return best;
    }

    public static float minPairwiseSimilarity(List<float[]> templates) {
        if (templates == null || templates.size() < 2) {
            return 1f;
        }
        float min = 1f;
        for (int i = 0; i < templates.size(); i++) {
            for (int j = i + 1; j < templates.size(); j++) {
                min = Math.min(min, cosine(templates.get(i), templates.get(j)));
            }
        }
        return min;
    }

    private static void normalize(float[] vector) {
        double sum = 0;
        for (float value : vector) {
            sum += value * value;
        }
        if (sum <= 1e-9) {
            return;
        }
        float scale = (float) (1.0 / Math.sqrt(sum));
        for (int i = 0; i < vector.length; i++) {
            vector[i] *= scale;
        }
    }

    private static byte[] readAsset(Context context, String name) throws Exception {
        try (InputStream in = context.getAssets().open(name);
             ByteArrayOutputStream out = new ByteArrayOutputStream(4 * 1024 * 1024)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    public static String engineLabel() {
        return "MobileFaceNet 128-D / " + Build.CPU_ABI;
    }
}
