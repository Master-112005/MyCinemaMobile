# ProGuard rules for MyCinema. The app has minification disabled; these keep
# the JNI-backed sherpa-onnx recogniser classes intact if it is ever enabled.
-keep class com.k2fsa.sherpa.onnx.** { *; }
