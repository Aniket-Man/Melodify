# Retrofit/OkHttp ship their own consumer rules; these silence R8 warnings
# on optional dependencies they reference reflectively but this app doesn't use.
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# JNI exports use the Kotlin class and method names verbatim.
-keep class com.aniket.melodify.app.playback.NativeAudioEngine { *; }
-keep class com.aniket.melodify.app.data.lossless.NativeSecrets { *; }

# kotlinx.serialization: keep generated serializers and Serializable models
-keepclassmembers class com.aniket.melodify.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.aniket.melodify.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.aniket.melodify.app.**$$serializer { *; }
-keepclassmembers @kotlinx.serialization.Serializable class * {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses @kotlinx.serialization.Serializable class * { *; }
-keep,includedescriptorclasses class * implements kotlinx.serialization.KSerializer { *; }

# Room: entities/DAOs are referenced by generated code via reflection-free
# codegen already, but keep annotations so schema export keeps working.
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao class *

# Hilt/Dagger generated components
-keep class dagger.hilt.internal.aggregatedroot.codegen.** { *; }
-keep class hilt_aggregated_deps.** { *; }

# Glance app widgets and action callbacks
-keep class * implements androidx.glance.appwidget.action.ActionCallback { *; }
-keep class * extends androidx.glance.appwidget.action.ActionCallback { *; }
-keep class * extends androidx.glance.appwidget.GlanceAppWidget { *; }
-keep class * extends androidx.glance.appwidget.GlanceAppWidgetReceiver { *; }
-keep class com.aniket.melodify.app.widget.** { *; }

# HTML parsing used by Genius lyrics / sanitizer
-keep class org.jsoup.** { *; }
-dontwarn org.jsoup.**
-dontwarn java.beans.**

# InnerTubeX is reached through the Kotlin-compatibility reflection boundary;
# retain its public constructors/models and the selected Ktor engine in release
# variants so extraction cannot be removed as unreachable code.
-keep class com.metrolist.innertubex.** { *; }
-keep class io.ktor.client.HttpClientJvmKt { *; }
-keep class io.ktor.client.HttpClientKt { *; }
-keep class io.ktor.client.engine.cio.** { *; }
-keep class io.ktor.client.engine.okhttp.** { *; }
-keep class io.ktor.client.HttpClientConfig { *; }

# Kyant Backdrop (AndroidLiquidGlass): AGSL RuntimeShader strings and
# RenderEffect bridges are reached via Compose runtime — keep in release builds.
-keep class com.kyant.backdrop.** { *; }
-keep class com.kyant.shapes.** { *; }

# Silence R8 missing-class warnings for Kotlin 2.x standard library and IO additions
# referenced by the InnerTubeX runtime jar.
-dontwarn kotlin.**
-dontwarn kotlinx.io.**
-dontwarn kotlinx.coroutines.**
-dontwarn kotlinx.serialization.**
-dontwarn com.metrolist.innertubex.**
-dontwarn io.ktor.**

# Keep all InnerTube Search, Browse, and Music JSON data models
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers @androidx.annotation.Keep class * { *; }
-keep class com.aniket.melodify.app.data.music.** { *; }
-keepclassmembers class com.aniket.melodify.app.data.music.** { *; }
-keep class com.aniket.melodify.app.data.podcast.** { *; }
-keepclassmembers class com.aniket.melodify.app.data.podcast.** { *; }


# Keep Media3 FFmpeg extension classes constructed directly or via reflection.
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer { *; }
-keep class androidx.media3.decoder.ffmpeg.FfmpegLibrary { *; }

# Shrink and optimize, but do not rename classes/members. LastWave is open
# source, so renaming hides nothing, and the scrambled single-letter names
# (a.b.c) are what Huorong's static TrojanDropper/Android.Agent heuristic
# matched: the unobfuscated rawRelease build of the same code scans clean.
-dontobfuscate

# Keep Wear OS Data Layer listener and shared protocol models
-keep class com.aniket.melodify.core.sync.** { *; }
-keep class * extends com.google.android.gms.wearable.WearableListenerService { <init>(...); }

# PDFBox checks for the optional JP2Android decoder and throws a handled
# MissingImageReaderException if absent. Melodify does not bundle JP2Android.
-dontwarn com.gemalto.jp2.JP2Decoder

# MlKitInitProvider discovers both registrars by manifest name and calls the
# no-arg constructors reflectively. The v5.4.18 release DEX lost both constructors.
-keep class com.google.mlkit.common.internal.CommonComponentRegistrar { public <init>(); }
-keep class com.google.mlkit.nl.translate.NaturalLanguageTranslateRegistrar { public <init>(); }


# The PDF backend is loaded reflectively; retain its constructor and JNI names.
-keep class com.aniket.melodify.app.data.audiobook.engine.NativePdfNarrationBackend { public <init>(android.content.Context); }
-keep class com.aniket.melodify.app.data.audiobook.engine.NativeSentencePiece { *; }
-keep class ai.onnxruntime.** { *; }

# Local cinematic-loop model runtimes use JNI to reach these Java classes.
# Preserve MediaPipe JNI entry points, but allow the unused graph profiling API
# to be removed. tasks-vision does not package its optional profiling proto.
-keep class !com.google.mediapipe.framework.GraphProfiler,!com.google.mediapipe.tasks.vision.imageembedder.**,com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.proto.CalculatorProfileProto$CalculatorProfile
# Tasks loads graph configurations, not the optional graph-template overload.
-dontwarn com.google.mediapipe.proto.GraphTemplateProto$CalculatorGraphTemplate
-keep class org.tensorflow.lite.** { *; }


# MediaPipe 1.5's optional ImageEmbedderLiteRtLmExecutorImpl is unused.
# Keep the detector and mask JNI rules intact. Melodify embeds images via ONNX.
-dontwarn com.google.ai.edge.litertlm.Backend$CPU
-dontwarn com.google.ai.edge.litertlm.Backend$GPU
-dontwarn com.google.ai.edge.litertlm.Backend$NPU
-dontwarn com.google.ai.edge.litertlm.Backend
-dontwarn com.google.ai.edge.litertlm.EmbeddingEngine
-dontwarn com.google.ai.edge.litertlm.EmbeddingEngineConfig
-dontwarn com.google.ai.edge.litertlm.EmbeddingOptions
-dontwarn com.google.ai.edge.litertlm.EmbeddingResponse
-dontwarn com.google.ai.edge.litertlm.InputData$Image
