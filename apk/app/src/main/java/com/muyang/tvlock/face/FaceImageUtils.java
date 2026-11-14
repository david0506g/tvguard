package com.muyang.tvguard.face;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PointF;
import android.graphics.Rect;
import android.media.FaceDetector;
import android.media.Image;
import android.util.Log;

import java.nio.ByteBuffer;

/** Camera frames -> ARGB bitmap -> Android face detector -> aligned 112x112 crop. */
public final class FaceImageUtils {
    private static final String TAG = "TVGuardFaceImage";
    private static final int DETECT_MAX_SIDE = 640;
    private static final float TARGET_EYE_DISTANCE = 38f;
    private static final float TARGET_EYE_Y = 46f;

    private FaceImageUtils() {
    }

    public static final class Analysis {
        public final Bitmap face112;
        public final float score;
        public final String issue;

        private Analysis(Bitmap face112, float score, String issue) {
            this.face112 = face112;
            this.score = score;
            this.issue = issue;
        }
    }

    /** Convert YUV_420_888 to an upright ARGB bitmap, applying a clockwise rotation. */
    public static Bitmap yuvToBitmap(Image image, int rotationDegrees) {
        if (image == null) {
            return null;
        }
        int width = image.getWidth();
        int height = image.getHeight();
        Image.Plane[] planes = image.getPlanes();
        if (planes.length < 3) {
            return null;
        }
        ByteBuffer yBuffer = planes[0].getBuffer();
        ByteBuffer uBuffer = planes[1].getBuffer();
        ByteBuffer vBuffer = planes[2].getBuffer();
        int yRow = planes[0].getRowStride();
        int yPixel = planes[0].getPixelStride();
        int uRow = planes[1].getRowStride();
        int uPixel = planes[1].getPixelStride();
        int vRow = planes[2].getRowStride();
        int vPixel = planes[2].getPixelStride();
        int[] pixels = new int[width * height];
        int index = 0;
        for (int y = 0; y < height; y++) {
            int yBase = y * yRow;
            int uvY = (y >> 1);
            for (int x = 0; x < width; x++) {
                int yv = yBuffer.get(yBase + x * yPixel) & 0xff;
                int uvIndex = uvY * uRow + (x >> 1) * uPixel;
                int uv = uBuffer.get(uvIndex) & 0xff;
                int vv = vBuffer.get(uvY * vRow + (x >> 1) * vPixel) & 0xff;
                int c = yv - 16;
                if (c < 0) {
                    c = 0;
                }
                int d = uv - 128;
                int e = vv - 128;
                int r = (298 * c + 409 * e + 128) >> 8;
                int g = (298 * c - 100 * d - 208 * e + 128) >> 8;
                int b = (298 * c + 516 * d + 128) >> 8;
                if (r < 0) r = 0; else if (r > 255) r = 255;
                if (g < 0) g = 0; else if (g > 255) g = 255;
                if (b < 0) b = 0; else if (b > 255) b = 255;
                pixels[index++] = 0xff000000 | (r << 16) | (g << 8) | b;
            }
        }
        Bitmap bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888);
        if (rotationDegrees == 0) {
            return bitmap;
        }
        Matrix matrix = new Matrix();
        matrix.postRotate(rotationDegrees);
        Bitmap rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(),
                matrix, true);
        if (rotated != bitmap) {
            bitmap.recycle();
        }
        return rotated;
    }

    public static Analysis detectAndAlign(Bitmap upright) {
        if (upright == null || upright.isRecycled()) {
            return new Analysis(null, 0f, "请正对摄像头");
        }
        int fullW = upright.getWidth();
        int fullH = upright.getHeight();
        if (fullW < 160 || fullH < 120) {
            return new Analysis(null, 0f, "摄像头画面尺寸异常");
        }
        float scale = Math.min(1f, DETECT_MAX_SIDE / (float) Math.max(fullW, fullH));
        int detectW = Math.max(16, Math.round(fullW * scale));
        int detectH = Math.max(12, Math.round(fullH * scale));
        if ((detectW & 1) != 0) detectW--;
        if ((detectH & 1) != 0) detectH--;
        Bitmap detect = Bitmap.createBitmap(detectW, detectH, Bitmap.Config.RGB_565);
        Canvas canvas = new Canvas(detect);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        canvas.drawBitmap(upright, new Rect(0, 0, fullW, fullH),
                new Rect(0, 0, detectW, detectH), paint);
        FaceDetector.Face[] faces = new FaceDetector.Face[3];
        FaceDetector detector = new FaceDetector(detectW, detectH, faces.length);
        int count = detector.findFaces(detect, faces);
        FaceDetector.Face best = null;
        float bestArea = 0f;
        float bestConfidence = 0f;
        PointF midpoint = new PointF();
        for (int i = 0; i < count; i++) {
            FaceDetector.Face face = faces[i];
            if (face == null) {
                continue;
            }
            float confidence = face.confidence();
            float eyeDistance = face.eyesDistance();
            if (confidence < 0.18f || eyeDistance < 12f) {
                continue;
            }
            float area = eyeDistance * eyeDistance;
            if (area > bestArea) {
                face.getMidPoint(midpoint);
                bestArea = area;
                best = face;
                bestConfidence = confidence;
            }
        }
        if (best == null) {
            detect.recycle();
            return new Analysis(null, 0f, "请正对摄像头，让脸部处于画面中央");
        }
        PointF mid = new PointF();
        best.getMidPoint(mid);
        float eyeDistanceDetect = best.eyesDistance();
        float sx = fullW / (float) detectW;
        float sy = fullH / (float) detectH;
        float scaleAvg = (sx + sy) / 2f;
        float midX = mid.x * sx;
        float midY = mid.y * sy;
        float eyeDistance = eyeDistanceDetect * scaleAvg;
        detect.recycle();

        float side = eyeDistance * 112f / TARGET_EYE_DISTANCE;
        float left = midX - side / 2f;
        float top = midY - (TARGET_EYE_Y / 112f) * side;
        if (side < 70f) {
            return new Analysis(null, bestConfidence, "请靠近摄像头一些");
        }
        if (left < 0f || top < 0f || left + side > fullW || top + side > fullH) {
            return new Analysis(null, bestConfidence, "请将头部完整放在画面中央");
        }
        int cropLeft = Math.round(left);
        int cropTop = Math.round(top);
        int cropSide = Math.round(side);
        if (cropSide < 32) {
            return new Analysis(null, bestConfidence, "请靠近摄像头一些");
        }
        Bitmap crop;
        try {
            crop = Bitmap.createBitmap(upright, cropLeft, cropTop, cropSide, cropSide);
        } catch (IllegalArgumentException e) {
            return new Analysis(null, bestConfidence, "脸离画面边缘太近，请坐正");
        }
        Bitmap face = Bitmap.createScaledBitmap(crop, 112, 112, true);
        if (face != crop) {
            crop.recycle();
        }
        return new Analysis(face, bestConfidence, null);
    }

    public static void safeRecycle(Bitmap bitmap) {
        if (bitmap != null && !bitmap.isRecycled()) {
            try {
                bitmap.recycle();
            } catch (Exception e) {
                Log.w(TAG, "Could not recycle bitmap");
            }
        }
    }
}
