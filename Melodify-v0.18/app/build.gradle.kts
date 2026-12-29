import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream
import java.io.DataInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipFile
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Properties
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

var nativeVaultCertPrefix = "PLACEHOLDER_REPLACE_WITH_YOUR_CERT_SHA256"
var nativeVaultSecret = ""

fun readCertSha256Hex(keystoreBytes: ByteArray?, storePassword: String, keyAlias: String): String? {
    if (keystoreBytes == null || keystoreBytes.isEmpty()) return null
    val digest = MessageDigest.getInstance("SHA-256")
    val types = listOf("PKCS12", "JKS", KeyStore.getDefaultType()).distinct()
    val pwCandidates: List<CharArray?> = if (storePassword.isEmpty()) {
        listOf(charArrayOf(), null)
    } else {
        listOf(storePassword.toCharArray(), null)
    }
    for (ksType in types) {
        for (pw in pwCandidates) {
            try {
                val ks = KeyStore.getInstance(ksType)
                ks.load(keystoreBytes.inputStream(), pw)
                val aliases = mutableListOf<String>()
                val aliasEnum = ks.aliases()
                while (aliasEnum.hasMoreElements()) aliases += aliasEnum.nextElement()
                val cert = ks.getCertificate(keyAlias)
                    ?: aliases.firstOrNull { it.equals(keyAlias, ignoreCase = true) }?.let { ks.getCertificate(it) }
                    ?: aliases.mapNotNull { ks.getCertificate(it) }.firstOrNull()
                if (cert != null) {
                    return digest.digest(cert.encoded).joinToString("") { "%02x".format(it) }
                }
            } catch (_: Exception) {
            }
        }
    }
    return null
}

abstract class PrepareNativeBridgeTask : DefaultTask() {
    @get:OutputFile
    abstract val headerFile: RegularFileProperty

    @get:Internal
    abstract val bridgeCppFile: RegularFileProperty

    @get:Input
    abstract val certPrefix: Property<String>

    @get:Input
    abstract val stateFingerprint: Property<String>

    @get:Internal
    abstract val plainSecret: Property<String>

    @TaskAction
    fun generate() {
        val outHeader = headerFile.get().asFile
        val cppFile = bridgeCppFile.get().asFile
        val cert = certPrefix.get()
        val fp = stateFingerprint.get()
        val secret = plainSecret.get()

        if (outHeader.isFile && outHeader.useLines { it.firstOrNull()?.trim() } == "// fp:$fp") {
            return
        }

        val existedBefore = outHeader.exists()
        val secretBytes = secret.toByteArray(Charsets.UTF_8)
        if (secretBytes.size > 128) {
            throw GradleException("ADDON_CLIENT_SECRET exceeds 128-byte native buffer")
        }

        val sb = StringBuilder()
        sb.append("// fp:").append(fp).append('\n')
        sb.append("#pragma once\n#include <cstddef>\n#include <cstdint>\n\n")
        sb.append("constexpr char EXPECTED_CERT_PREFIX[] = \"").append(cert).append("\";\n\n")

        if (secretBytes.isEmpty()) {
            sb.append("static const uint8_t CLIENT_SECRET_SALT[16] = {0};\n")
            sb.append("static constexpr size_t CLIENT_SECRET_TOTAL_LEN = 0;\n")
            sb.append("static constexpr int CLIENT_SECRET_FRAGMENT_COUNT = 0;\n")
            sb.append("struct Fragment { const uint8_t* data; uint8_t len; uint8_t mask; };\n")
            sb.append("static const Fragment CLIENT_SECRET_FRAGMENTS[] = { {nullptr, 0, 0} };\n")
        } else {
            val rng = SecureRandom()
            val salt = ByteArray(16).also { rng.nextBytes(it) }
            val keyBytes = if (cert.startsWith("PLACEHOLDER")) {
                MessageDigest.getInstance("SHA-256")
                    .digest("LASTWAVE_DEV_FALLBACK_KEY".toByteArray(Charsets.UTF_8))
            } else {
                cert.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            }

            val keystream = ByteArray(secretBytes.size)
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))
            var generated = 0
            var counter = 0
            while (generated < secretBytes.size) {
                val msg = ByteArray(salt.size + 4)
                System.arraycopy(salt, 0, msg, 0, salt.size)
                msg[salt.size] = ((counter ushr 24) and 0xFF).toByte()
                msg[salt.size + 1] = ((counter ushr 16) and 0xFF).toByte()
                msg[salt.size + 2] = ((counter ushr 8) and 0xFF).toByte()
                msg[salt.size + 3] = (counter and 0xFF).toByte()
                val block = mac.doFinal(msg)
                val n = minOf(block.size, secretBytes.size - generated)
                System.arraycopy(block, 0, keystream, generated, n)
                generated += n
                counter++
            }

            val ciphertext = ByteArray(secretBytes.size) { i ->
                (secretBytes[i].toInt() xor keystream[i].toInt()).toByte()
            }

            val chunkSize = maxOf(1, ciphertext.size / 8)
            val fragments = mutableListOf<Pair<ByteArray, Int>>()
            var off = 0
            while (off < ciphertext.size) {
                val end = minOf(off + chunkSize, ciphertext.size)
                val mask = 0x10 + rng.nextInt(0xEF)
                val xored = ByteArray(end - off) { i ->
                    ((ciphertext[off + i].toInt() and 0xFF) xor mask).toByte()
                }
                fragments += (xored to mask)
                off = end
            }

            val reconCipher = ByteArray(secretBytes.size)
            var rOff = 0
            for ((xored, mask) in fragments) {
                for (b in xored) {
                    reconCipher[rOff++] = ((b.toInt() and 0xFF) xor mask).toByte()
                }
            }
            val reconSecret = ByteArray(secretBytes.size) { i ->
                (reconCipher[i].toInt() xor keystream[i].toInt()).toByte()
            }
            if (!reconSecret.contentEquals(secretBytes)) {
                throw GradleException("Native bridge header verification failed")
            }

            val saltHex = salt.joinToString(",") { "0x%02X".format(it.toInt() and 0xFF) }
            sb.append("static const uint8_t CLIENT_SECRET_SALT[16] = {$saltHex};\n")
            sb.append("static constexpr size_t CLIENT_SECRET_TOTAL_LEN = ${secretBytes.size};\n")
            sb.append("static constexpr int CLIENT_SECRET_FRAGMENT_COUNT = ${fragments.size};\n\n")
            fragments.forEachIndexed { idx, (xored, _) ->
                val hex = xored.joinToString(",") { "0x%02X".format(it.toInt() and 0xFF) }
                sb.append("static const uint8_t CS$idx[] = {$hex};\n")
            }
            sb.append("\nstruct Fragment {\n    const uint8_t* data;\n    uint8_t len;\n    uint8_t mask;\n};\n\n")
            sb.append("static const Fragment CLIENT_SECRET_FRAGMENTS[] = {\n")
            fragments.forEachIndexed { idx, (xored, mask) ->
                sb.append("    {CS$idx, ${xored.size}, 0x%02X},\n".format(mask))
            }
            sb.append("};\n")
        }

        outHeader.parentFile?.mkdirs()
        outHeader.writeText(sb.toString(), Charsets.UTF_8)
        // Refresh mtime on initial creation so Ninja adds the header to its depfile.
        if (!existedBefore && cppFile.exists()) {
            cppFile.setLastModified(System.currentTimeMillis())
        }
    }
}

val testNativeAudiobooks = providers.gradleProperty("melodifyNativeAudiobooksPrototype").orNull == "true"

val candidateNativeAudiobooks = providers.gradleProperty("melodifyNativeAudiobooks").orNull == "true"


// Versioned upstream model bytes are checked before entering packaged assets. A cached
// build needs no model download, and the application never fetches executable models.
val loopModelAssets = layout.buildDirectory.dir("generated/loopModelAssets")
val loopModelSources = mapOf(
    "transnetv2.onnx" to Pair(
        "https://huggingface.co/elya5/transnetv2/resolve/e1cfcb717af91e41ffb84b5fd851505682c576ee/transnetv2.onnx",
        "c4d54a682bace32f25136ef83ca2c9d403e8f8193775efeb995172a0d95a8e0c"
    ),
    "rtmpose.onnx" to Pair(
        "https://huggingface.co/bukuroo/RTMPose-ONNX/resolve/17b0269964906abde92830696d3040d41fa4c67f/rtmpose-m-wholebody.onnx",
        "465259a2e6c0f434ec5a5097640d6a439106c423e942ddbab7c6eaa02cc00c8a"
    ),
    "posec3d.onnx" to Pair(
        "https://download.openmmlab.com/mmaction/v1.0/skeleton/posec3d/slowonly_r50_8xb32-u48-240e_k400-keypoint/slowonly_r50_8xb32-u48-240e_k400-keypoint_20230731-7f498b55.pth",
        "8293b392cfac5a1441eae6035e7e4b5682097e34bca9c8d9d850043daff26ae8"
    ),
    "pose_landmarker_heavy.task" to Pair(
        "https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_heavy/float16/1/pose_landmarker_heavy.task",
        "64437af838a65d18e5ba7a0d39b465540069bc8aae8308de3e318aad31fcbc7b"
    ),
    "face_landmarker.task" to Pair(
        "https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task",
        "64184e229b263107bc2b804c6625db1341ff2bb731874b0bcc2fe6544e0bc9ff"
    ),
    "selfie-multiclass.tflite" to Pair(
        "https://storage.googleapis.com/mediapipe-models/image_segmenter/selfie_multiclass_256x256/float32/latest/selfie_multiclass_256x256.tflite",
        "c6748b1253a99067ef71f7e26ca71096cd449baefa8f101900ea23016507e0e0"
    ),
    "edge.task" to Pair(
        "https://huggingface.co/litert-community/MediaPipe-MaskTracker-EdgeTAM/resolve/c9daf43c6af40a0670c414c0173218f5c67d0ab5/edgetam_S256_m2_fp16.task",
        "96d3b494082c7a36940cab7bbd49f0a65b02969489bdf65b35bd0efcd0a8ed6a"
    ),
    "depth-small.onnx" to Pair(
        "https://huggingface.co/onnx-community/depth-anything-v2-small/resolve/4472b7362082ad9968fee890ca0f1e5aca36b93d/onnx/model_quantized.onnx",
        "fcf51f1b230362b28690bb9d1809bf0431f29cad20534e3f589bd7285547f20d"
    ),
    "osnet.onnx" to Pair(
        "https://huggingface.co/anriha/osnet_x0_25_msmt17/resolve/1e22b925c70caa5591e9fab3f5540af8484bcad8/osnet_x0_25_msmt17.onnx",
        "e78604f4ccda49b8f41cd0f8f7303800ce75d2361895ebb0729513c1bf53d277"
    ),
    "yolo11s-pose.onnx" to Pair(
        "https://huggingface.co/mobilint/YOLO11s-pose/resolve/103bb1e0b9fc5316d0f21ee678178d0229666dd0/yolo11s-pose.onnx",
        "11ff2fb795f0a191c7a57d71414c27d3487162e703199df5c6e41e9b0f2a1226"
    ),
    "mobileclip2-s0-vision-fp16.onnx" to Pair(
        "https://huggingface.co/AX1Y2JP/MobileCLIP2-S0-ONNX/resolve/9971c65bae8897db04f882b936a382226caf84b5/onnx/vision_model_fp16.onnx",
        "514949dbcafd6ba5b22795a9f9c3801adc8bc668de7bd7a9a1b5c8238f6f68fb"
    ),
    "nanodet-plus-int8.onnx" to Pair(
        "https://media.githubusercontent.com/media/opencv/opencv_zoo/48b10fa505aeb51fbd127fc60a5c660040e823b7/models/object_detection_nanodet/object_detection_nanodet_2022nov_int8.onnx",
        "8dd32b85f2d273e9047f1d6b59e0b2fd008b1076338107bb547ac28942cdf90b"
    ),
    "efficientdet-lite0-int8.tflite" to Pair(
        "https://storage.googleapis.com/mediapipe-models/object_detector/efficientdet_lite0/int8/1/efficientdet_lite0.tflite",
        "0720bf247bd76e6594ea28fa9c6f7c5242be774818997dbbeffc4da460c723bb"
    ),
    "blazeface-full-sparse.tflite" to Pair(
        "https://huggingface.co/litert-community/MediaPipe-FaceDetector-BlazeFace-Full-Range-Sparse/resolve/06e2fd00dfe029e84b5bf1caa23e0c4c542e83e7/blaze_face_full_range_sparse.tflite",
        "2c3728e6da56f21e21a320433396fb06d40d9088f2247c05e5635a688d45dfe1"
    ),
    "movenet-lightning-int8.tflite" to Pair(
        "https://www.kaggle.com/api/v1/models/google/movenet/tfLite/singlepose-lightning-tflite-int8/1/download",
        "cd7cc22fa946e5d146a7b98d496853e1923e22828d3972d579973f27f91bb105"
    )
)
val prepareLoopModels = tasks.register("prepareLoopModels") {
    inputs.property("modelSources", loopModelSources.mapValues { it.value.first + "|" + it.value.second })
    val graph = rootProject.file("tools/posec3d.graph")
    inputs.file(graph)
    outputs.dir(loopModelAssets)
    doLast {
        val dir = outputs.files.singleFile.resolve("loop-models")
        dir.mkdirs()
        fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString("") { "%02x".format(it) }
        @Suppress("UNCHECKED_CAST")
        val sources = inputs.properties.getValue("modelSources") as Map<String, String>
        for ((name, pinned) in sources) {
            val source = pinned.substringBeforeLast('|') to pinned.substringAfterLast('|')
            val out = dir.resolve(name)
            if (out.isFile && sha(out.readBytes()) == source.second) continue
            val maxModelBytes = if (name == "rtmpose.onnx") 72 * 1024 * 1024 else if (name in setOf("pose_landmarker_heavy.task", "transnetv2.onnx", "posec3d.onnx")) 32 * 1024 * 1024 else if (name == "depth-small.onnx") 30 * 1024 * 1024 else if (name == "yolo11s-pose.onnx" || name == "edge.task") 42 * 1024 * 1024 else if (name == "mobileclip2-s0-vision-fp16.onnx" || name == "selfie-multiclass.tflite") 24 * 1024 * 1024 else 12 * 1024 * 1024
            var downloaded: ByteArray? = null
            for (attempt in 1..3) {
                try {
                    println("Fetching pinned loop model $name (attempt $attempt/3)")
                    val connection = URI.create(source.first).toURL().openConnection()
                    connection.connectTimeout = 30_000
                    connection.readTimeout = 90_000
                    downloaded = connection.getInputStream().use { it.readNBytes(maxModelBytes + 1) }
                    break
                } catch (error: java.io.IOException) {
                    if (attempt == 3) throw error
                    Thread.sleep(attempt * 5_000L)
                }
            }
            val archive = checkNotNull(downloaded)
            require(archive.size <= maxModelBytes) { "Loop model exceeds size budget: $name" }
            val bytes = if (name == "posec3d.onnx") {
                require(sha(archive) == "7f498b55d56c27a53e4dd372311089df140c0b98a7bc97700b02f9e70dc00d80")
                val tensors = mutableMapOf<String,ByteArray>()
                val checkpoint = File.createTempFile("k400-", ".zip", temporaryDir)
                try {
                    checkpoint.writeBytes(archive)
                    ZipFile(checkpoint).use { zip ->
                        for (entry in zip.entries()) if (entry.name.startsWith("archive/data/")) {
                            tensors[entry.name] = zip.getInputStream(entry).use { it.readBytes() }
                        }
                    }
                } finally { checkpoint.delete() }
                val result = ByteArrayOutputStream()
                DataInputStream(GZIPInputStream(Base64.getMimeDecoder().decode(graph.readText()).inputStream())).use { input ->
                    while (true) {
                        result.write(input.readNBytes(input.readInt()))
                        var ch = input.read()
                        if (ch < 0) break
                        val key = StringBuilder()
                        while (ch != 10) {
                            require(ch in 32..126)
                            key.append(ch.toChar())
                            ch = input.read()
                        }
                        result.write(tensors.getValue(key.toString()))
                    }
                }
                result.toByteArray()
            } else if (name == "movenet-lightning-int8.tflite") {
                // Google's versioned Kaggle archive contains exactly one model, 4.tflite.
                // Parse only that member, never extract paths supplied by a remote tar.
                GZIPInputStream(archive.inputStream()).use { gz ->
                    val header = gz.readNBytes(512)
                    require(header.size == 512 && String(header, 0, 100, Charsets.US_ASCII).trimEnd('\u0000') == "4.tflite")
                    val size = String(header, 124, 12, Charsets.US_ASCII).trim('\u0000', ' ').toInt(8)
                    require(size in 1..(5 * 1024 * 1024))
                    gz.readNBytes(size).also { require(it.size == size) }
                }
            } else archive
            require(sha(bytes) == source.second) { "SHA-256 mismatch for loop model $name" }
            val tmp = dir.resolve("$name.tmp")
            tmp.writeBytes(bytes)
            Files.move(tmp.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

android {
    sourceSets.getByName("main").assets.srcDir(loopModelAssets.get().asFile)
    androidResources.noCompress += "tflite"
    androidResources.noCompress += "onnx"
    if (candidateNativeAudiobooks) {
        sourceSets.getByName("main").java.srcDir("src/enginePrototype/java")
    } else if (testNativeAudiobooks) {
        sourceSets.getByName("debug").java.srcDir("src/enginePrototype/java")
    }
    if (testNativeAudiobooks) {
        sourceSets.getByName("androidTest").java.srcDir("src/enginePrototype_androidTest/java")
    }
    namespace = "com.aniket.melodify.app"
    val updateRepo = providers.gradleProperty("melodifyUpdateRepo").orNull.orEmpty().trim()
    require(updateRepo.isEmpty() || updateRepo.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]*/[A-Za-z0-9_.-]+"))) {
        "melodifyUpdateRepo must be a public release repository in owner/name format."
    }
    compileSdk = 37
    ndkVersion = "28.2.13676358"

    val localProps = Properties().apply {
        val localPropsFile = rootProject.file("local.properties")
        if (localPropsFile.exists()) {
            localPropsFile.inputStream().use { load(it) }
        }
        val envFile = rootProject.file(".env")
        if (envFile.exists()) {
            envFile.readLines().forEach { line ->
                val trimmed = line.trim()
                if (trimmed.isNotEmpty() && !trimmed.startsWith("#") && trimmed.contains("=")) {
                    val parts = trimmed.split("=", limit = 2)
                    setProperty(parts[0].trim(), parts[1].trim())
                }
            }
        }
    }

    fun resolveSecret(vararg keys: String): String {
        for (key in keys) {
            val fromEnv = System.getenv(key)
            if (!fromEnv.isNullOrBlank()) return fromEnv.trim().replace("\r", "").replace("\n", "").replace("\"", "").replace("\\", "")
            val fromGradle = project.findProperty(key) as? String
            if (!fromGradle.isNullOrBlank()) return fromGradle.trim().replace("\r", "").replace("\n", "").replace("\"", "").replace("\\", "")
            val fromLocal = localProps.getProperty(key)
            if (!fromLocal.isNullOrBlank()) return fromLocal.trim().replace("\r", "").replace("\n", "").replace("\"", "").replace("\\", "")
            val dotEnv = rootProject.file(".env")
            if (dotEnv.isFile) {
                dotEnv.useLines { lines ->
                    for (line in lines) {
                        val trimmed = line.trim()
                        if (trimmed.startsWith("$key=")) {
                            val v = trimmed.substringAfter("=").trim().replace("\"", "").replace("\\", "")
                            if (v.isNotBlank()) return v
                        }
                    }
                }
            }
        }
        return ""
    }

    // vivo Origin Island / music widget build: `-PvivoOrigin=true`.
    // OriginOS only follows apps whose package name is on vivo's own
    // allowlist (a system setting no app can write), so this ships the same
    // app under an allowlisted package. It installs as a separate app, cannot
    // sit next to that package's real app, and keeps its own data.
    // The list differs by OriginOS version/region: com.spotify.music is missing
    // on many phones, while com.tencent.qqmusic is user-confirmed to show on the
    // island and is almost never already installed outside China.
    val vivoOrigin = (project.findProperty("vivoOrigin") as? String)?.toBoolean() == true

    defaultConfig {
        applicationId = if (vivoOrigin) "com.tencent.qqmusic" else "com.aniket.melodify.player"
        buildConfigField("boolean", "VIVO_ORIGIN", vivoOrigin.toString())
        buildConfigField("boolean", "NATIVE_AUDIOBOOK_ENGINES", (candidateNativeAudiobooks || testNativeAudiobooks).toString())
        buildConfigField("String", "SENTRY_DSN", "\"\"")
        minSdk = (project.findProperty("minSdk") as? String)?.toIntOrNull() ?: 29
        targetSdk = 35
        buildConfigField("String", "MELODIFY_UPDATE_REPO", "\"$updateRepo\"")
        versionCode = 83
        versionName = "6.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        (project.findProperty("targetAbis") as? String)?.let { prop ->
            ndk {
                abiFilters.addAll(prop.split(",").map { it.trim() }.filter { it.isNotEmpty() })
            }
        }

        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    // Android 15+ can boot with 16 KB memory pages; all native
                    // libraries must be built/aligned accordingly. Ignored
                    // harmlessly by NDK toolchains that predate the flag.
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
                    "-DCMAKE_POLICY_VERSION_MINIMUM=3.5",
                )
                if (candidateNativeAudiobooks) {
                    arguments += "-DMELODIFY_SENTENCEPIECE_PROTOTYPE=ON"
                    targets.addAll(listOf("lastwave_audio", "melodify_sentencepiece"))
                }
                cFlags += "-Wl,-z,max-page-size=16384"
                cppFlags += "-Wl,-z,max-page-size=16384"
            }
        }
    }

    splits {
        abi {
            isEnable = false
        }
    }

    val requestsRelease =
        gradle.startParameter.taskNames.any {
            !it.startsWith("-") && !it.contains('.') && !it.endsWith("Test") && it.contains("Release", ignoreCase = true)
        }
    val base64Key = resolveSecret("SIGNING_KEY")
    val storeFilePath = resolveSecret("RELEASE_STORE_FILE")
    val storePasswordProp = resolveSecret("RELEASE_STORE_PASSWORD", "KEY_STORE_PASSWORD")
    val keyAliasProp = resolveSecret("RELEASE_KEY_ALIAS", "ALIAS").ifBlank { "release_key" }
    val keyPasswordProp = resolveSecret("RELEASE_KEY_PASSWORD", "KEY_PASSWORD").ifBlank { storePasswordProp }

    val decodedReleaseKeystoreBytes: ByteArray? = if (base64Key.isNotBlank()) {
        runCatching { Base64.getDecoder().decode(base64Key.trim()) }.getOrNull()
    } else {
        null
    }

    val releaseKeystoreFile: File? = when {
        decodedReleaseKeystoreBytes != null -> {
            val tempKeystore = layout.buildDirectory.file("signing/release.keystore").get().asFile
            tempKeystore.parentFile.mkdirs()
            tempKeystore.writeBytes(decodedReleaseKeystoreBytes)
            tempKeystore
        }
        storeFilePath.isNotBlank() -> file(storeFilePath)
        else -> null
    }

    signingConfigs {
        create("release_config") {
            if (releaseKeystoreFile != null && releaseKeystoreFile.exists() && storePasswordProp.isNotBlank()) {
                storeFile = releaseKeystoreFile
                storePassword = storePasswordProp
                keyAlias = keyAliasProp
                keyPassword = keyPasswordProp
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            } else {
                // Never silently fall back to the debug key for a release
                // variant. A release APK signed with the runner's random debug
                // key installs once, then every future update fails with
                // INSTALL_FAILED_UPDATE_INCOMPATIBLE (signature conflict) and
                // forces the user to uninstall and lose their data. apksigner
                // verify only proves *a* signature is valid, not whose it is,
                // so we must refuse to produce the APK in the first place.
                //
                // Only fail when a release variant is actually being requested,
                // so debug builds and unit tests keep working with no signing
                // secrets present on a dev machine.
                if (requestsRelease) {
                    throw GradleException(
                        "No release signing key found. Provide SIGNING_KEY (base64 " +
                            "keystore) or RELEASE_STORE_FILE + RELEASE_STORE_PASSWORD + " +
                            "RELEASE_KEY_ALIAS. Refusing to sign a release variant with " +
                            "the debug key."
                    )
                }
                initWith(getByName("debug"))
            }
        }
    }

    val addonClientSecret = resolveSecret("ADDON_CLIENT_SECRET")
    val explicitCertSha = resolveSecret("RELEASE_CERT_SHA256")
        .takeIf { it.matches(Regex("^[0-9a-fA-F]{64}$")) }
        ?.lowercase()
    val releaseCertBytes = decodedReleaseKeystoreBytes
        ?: releaseKeystoreFile?.takeIf { it.isFile }?.readBytes()
    val debugKeystoreBytes = signingConfigs.findByName("debug")?.storeFile
        ?.takeIf { it.isFile }?.readBytes()

    val effectiveCertPrefix = when {
        requestsRelease -> {
            val resolved = explicitCertSha ?: readCertSha256Hex(releaseCertBytes, storePasswordProp, keyAliasProp)
            if (addonClientSecret.isNotBlank() && resolved == null) {
                throw GradleException("Cannot resolve release certificate SHA-256 for native vault.")
            }
            resolved ?: "PLACEHOLDER_REPLACE_WITH_YOUR_CERT_SHA256"
        }
        addonClientSecret.isNotBlank() -> {
            readCertSha256Hex(debugKeystoreBytes, "android", "androiddebugkey")
                ?: "PLACEHOLDER_REPLACE_WITH_YOUR_CERT_SHA256"
        }
        else -> "PLACEHOLDER_REPLACE_WITH_YOUR_CERT_SHA256"
    }
    nativeVaultCertPrefix = effectiveCertPrefix
    nativeVaultSecret = addonClientSecret

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release_config")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        create("rawRelease") {
            initWith(getByName("release"))
            isMinifyEnabled = false
            isShrinkResources = false
            // Raw variant — no code/resource shrinking, no ProGuard/R8
            signingConfig = signingConfigs.getByName("release_config")
            // proguardFiles from initWith are ignored when minify is off
        }
        debug {
            if (testNativeAudiobooks && !candidateNativeAudiobooks) {
                externalNativeBuild {
                    cmake {
                        arguments += "-DMELODIFY_SENTENCEPIECE_PROTOTYPE=ON"
                        // The app only needs these libraries, not the SentencePiece CLI programs.
                        targets.addAll(listOf("lastwave_audio", "melodify_sentencepiece"))
                    }
                }
            }
            if (providers.gradleProperty("hybridSideBySide").orNull == "true") {
                applicationIdSuffix = ".hybridpreview"
            }
            isDebuggable = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // Required by org.jellyfin.media3:media3-ffmpeg-decoder AAR metadata.
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
        prefab = true
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            useLegacyPackaging = false
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
        ignoreWarnings = true
    }

    // Keep the phone variants and their source graph unchanged unless TV is requested.
    if (providers.gradleProperty("androidTv").orNull.toBoolean()) {
        sourceSets {
            getByName("main") {
                java.srcDir("src/tv/java")
                res.srcDir("src/tv/res")
            }
            getByName("test").java.srcDir("src/testTv/java")
            listOf("debug", "release", "rawRelease").forEach { name ->
                getByName(name).manifest.srcFile("src/tv/AndroidManifest.xml")
            }
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation("com.google.mediapipe:tasks-vision:1.5.0")
    implementation("com.google.ai.edge.litert:litert:1.4.2")
    // Shared with native audiobooks, also needed by the local loop person detector.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation(project(":core"))
    implementation(libs.play.services.wearable)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation("com.google.android.gms:play-services-cast-framework:22.3.1")
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.splashscreen)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.palette)

    // Home-screen "Now Playing" widget (Glance — Compose-style APIs over
    // RemoteViews), driven by the same MediaController access the local
    // scrobbler (MediaScrobbleListenerService) already holds.
    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.glance:glance-material3:1.1.1")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("androidx.work:work-multiprocess:2.10.1")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:text-recognition-devanagari:16.0.1")

    // Required even in a Compose-only app: Theme.Material3.DayNight.NoActionBar
    // (used as the AndroidManifest/splash theme parent in themes.xml) is an XML
    // style resource shipped by this artifact. androidx.compose.material3 is
    // Compose-only Kotlin and contributes no AAPT-resolvable style/ resources,
    // so without this dependency that parent can never be found by the linker.
    implementation(libs.material)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.kyant.backdrop)
    implementation(libs.kyant.shapes)
    // Android 13+ navigation optics; Kyant remains for existing surfaces and older devices.
    implementation(libs.fletchmckee.liquid)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    debugImplementation(libs.androidx.ui.tooling)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.sentry.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.serialization.protobuf)

    implementation(libs.retrofit.core)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.okhttp.core)
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation(libs.okhttp.logging)
    implementation(libs.jsoup)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.datastore.preferences)
    implementation(libs.coil.compose)
    // Lyrics sync uses the in-house reference implementation
    // (mirrors Metrolist/SimpMusic start-based active-index + per-frame
    // position, no external karaoke canvas). No gradle lyrics library.
    // Installs the baseline profiles bundled inside Compose (and other
    // androidx) AARs so hot UI paths are AOT-compiled on device instead of
    // running through JIT on first use — a large, zero-code smoothness win
    // for scrolling and animations in release builds.
    implementation(libs.androidx.profileinstaller)

    // Native in-app audio playback, background service, system media
    // controls, Bluetooth/headset controls and a MediaController-backed UI.
    implementation("androidx.media3:media3-exoplayer:1.9.0")
    implementation("androidx.media3:media3-transformer:1.9.0")
    implementation("androidx.media3:media3-session:1.9.0")
    // CarConnection: is the phone projecting to Android Auto (recent versions no longer set car UI mode).
    implementation("androidx.car.app:app:1.7.0")
    implementation("androidx.media3:media3-datasource-okhttp:1.9.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.9.0")
    // Segmented provider-module path: DASH chunk source + CDM decryption.
    // Pinned to the same 1.9.0 line as exoplayer/hls to match 16 KB FFmpeg.
    implementation("androidx.media3:media3-exoplayer-dash:1.9.0")
    // MediaBrowserServiceCompat/MediaSessionCompat bridge used by Android
    // Auto to browse the Melodify library and control the same player.
    implementation("androidx.media:media:1.7.0")

    // GPLv3 Media3-matched 16 KB-aligned FFmpeg software decoder (distribution must comply).
    // The renderer factory prefers FFmpeg for every codec it supports so all
    // devices decode through one deterministic, OEM-bug-free path; platform
    // decoders remain as automatic fallbacks.
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.9.0+1")

    // Backports java.time / NIO APIs below API 33.
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.0.4")

    // Low-latency native output. Version 1.10 remains API-compatible with the
    // requested Oboe 1.8+ baseline and exposes its CMake target through Prefab.
    implementation("com.google.oboe:oboe:1.10.0")

    // InnerTubeX is invoked through the compatibility adapter because its
    // current release is built with a newer Kotlin metadata version than the
    // app. Runtime-only keeps the app compiler on its existing Kotlin line.
    runtimeOnly(libs.innertubex)
    // InnerTubeX cipher-context fetches use Ktor's OkHttp engine so TLS follows
    // the same Android trust path as the app's working OkHttp requests. CIO
    // remains a fallback; the Android engine closed streams on cancellation.
    runtimeOnly("io.ktor:ktor-client-okhttp:3.6.2")
    runtimeOnly("io.ktor:ktor-client-cio:3.6.2")

    // Unit Testing dependencies
    testImplementation("junit:junit:4.13.2")
    // JVM release-feed tests need functional JSON objects instead of Android framework stubs.
    testImplementation("org.json:json:20240303")
    testImplementation("com.google.truth:truth:1.4.5")
    testImplementation("org.robolectric:robolectric:4.18")
    testImplementation("io.mockk:mockk:1.13.10")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // Bit-perfect USB exclusive output: audio_engine UsbAudioDriver.
    implementation(project(":audio:decent-usb-audio-driver"))
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        optIn.add("androidx.compose.foundation.ExperimentalFoundationApi")
        optIn.add("androidx.compose.material3.ExperimentalMaterial3ExpressiveApi")
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("compose_compiler_config.conf"))
}

configurations.all {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jetbrains.kotlin") {
            useVersion(libs.versions.kotlin.get())
        }
    }
}

tasks.withType<Test> {
    systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
    maxHeapSize = "2048m"
    if (System.getenv("CI") != null) {
        javaLauncher.set(project.extensions.getByType<org.gradle.jvm.toolchain.JavaToolchainService>().launcherFor {
            languageVersion.set(org.gradle.jvm.toolchain.JavaLanguageVersion.of(17))
        })
    }
}

val nativeVaultFp = MessageDigest.getInstance("SHA-256")
    .digest("$nativeVaultCertPrefix:$nativeVaultSecret".toByteArray(Charsets.UTF_8))
    .joinToString("") { "%02x".format(it) }

val prepareNativeBridge = tasks.register<PrepareNativeBridgeTask>("prepareNativeBridge") {
    headerFile.set(layout.projectDirectory.file("src/main/cpp/SecretsBridge_generated.h"))
    bridgeCppFile.set(layout.projectDirectory.file("src/main/cpp/SecretsBridge.cpp"))
    certPrefix.set(nativeVaultCertPrefix)
    stateFingerprint.set(nativeVaultFp)
    plainSecret.set(nativeVaultSecret)
}

tasks.matching {
    it.name == "preBuild" ||
        it.name.startsWith("configureCMake") ||
        it.name.startsWith("buildCMake") ||
        it.name.startsWith("externalNativeBuild")
}.configureEach {
    dependsOn(prepareNativeBridge)
}

// Model bytes must be present before any variant packages its assets.
tasks.matching { it.name == "preBuild" || it.name.matches(Regex("merge.*Assets")) }.configureEach {
    dependsOn(prepareLoopModels)
}

