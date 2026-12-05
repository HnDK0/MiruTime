# ONNX Runtime resolves its Java classes by exact name from JNI. The AAR ships
# no proguard rules, so without this R8 renames TensorInfo/OrtException/... and
# the release build loses the PP-OCR backend (en/zh/ko) at runtime.
-keep class ai.onnxruntime.** { *; }
