# Third-party notices

## MobileFaceNet model

- Source: Qualcomm AI Hub Models — https://huggingface.co/qualcomm/MobileFaceNet
- Model: `mobile_facenet-tflite-float` v0.66.0, `mobile_facenet.tflite`
- License: Apache License 2.0
- SHA-256: `2046ab776fba2ec7e420767ffe7eb74a7402a8412d3d7ea8b9f4ca8420e5f3d7`
- Input: 1×3×112×112 float32 (0..1), two-image verification graph; output 2×128 embeddings.

The model is bundled only for fully local face verification. The app does not send face
images, embeddings, templates, or match scores over the network.

## LiteRT (TensorFlow Lite runtime)

- Artifact: `com.google.ai.edge.litert:litert:2.3.2` and `com.google.ai.edge.litert:litert-api:2.3.2`
- Source: https://github.com/google-ai-edge/LiteRT
- License: Apache License 2.0
- Files bundled: `lib/arm64-v8a/libLiteRt.so`, `lib/armeabi-v7a/libLiteRt.so`

## Android face detector

`android.media.FaceDetector` is part of the Android framework, used only on-device for
face location; no image leaves the process.

## Other

- Android Keystore (framework) encrypts local face templates with AES-GCM.
- The app's own code is provided for this personal project; see the repository for source.

## Java-WebSocket

- Artifact: `org.java-websocket:Java-WebSocket:1.5.7`
- Source: https://github.com/TooTallNate/Java-WebSocket
- License: MIT License
- Purpose: authenticated WebSocket connection used only when the optional remote-grant feature is bound.

## SLF4J

- Artifacts: `org.slf4j:slf4j-api:1.7.36`, `org.slf4j:slf4j-nop:1.7.36`
- Source: https://www.slf4j.org/
- License: MIT License
- Purpose: Java-WebSocket logging facade, bound to NOP so no log output is sent off-device.

## ZXing core

- Artifact: `com.google.zxing:core:3.5.3`
- Source: https://github.com/zxing/zxing
- License: Apache License 2.0
- Purpose: generate the local TV binding QR code. No image or binding data leaves the TV except through the normal cloud registration request.
