# Studio EQ Release R8 / ProGuard Rules

# Keep Studio EQ models, runtime controllers, and DSP manifold classes
-keep class com.example.model.** { *; }
-keep class com.example.audio.** { *; }
-keep class com.example.dsp.** { *; }

# Keep Android DynamicsProcessing / AudioEffect APIs
-keep class android.media.audiofx.** { *; }
-dontwarn android.media.audiofx.DynamicsProcessing**

# Keep Kotlin Coroutines & AtomicFU internals cleanly
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-dontwarn kotlinx.coroutines.**

# Keep Mozilla Rhino (NewPipeExtractor JS engine) and suppress missing desktop java.beans.* references
-dontwarn java.beans.**
-dontwarn org.mozilla.javascript.**
-keep class org.mozilla.javascript.** { *; }

# Keep NewPipeExtractor reflectively-loaded timeago pattern classes (prevents R8 stripping causing "Localization is not supported")
-keep class org.schabi.newpipe.extractor.timeago.PatternsHolder { *; }
-keep class org.schabi.newpipe.extractor.timeago.patterns.** { *; }
-keep class org.schabi.newpipe.extractor.localization.** { *; }

# Keep ONNX Runtime Java/JNI classes and native entrypoints intact in R8 release builds
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
