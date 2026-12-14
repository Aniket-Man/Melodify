package com.aniket.melodify.app.data.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.aniket.melodify.app.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

data class UpdateInfo(
    val isChecking: Boolean = false,
    val isUpdateAvailable: Boolean = false,
    val latestVersion: String = "",
    val currentVersion: String = "",
    val releaseNotes: String = "",
    val releaseUrl: String = "",
    val downloadUrl: String? = null,
    val downloadFileName: String? = null,
    val isDismissed: Boolean = false,
    val message: String? = null,
    /** Release title and publish date, shown in the update dialog. */
    val releaseTitle: String = "",
    val publishedAt: String = "",
    val downloadSizeBytes: Long = 0L,
    /** The in-app update dialog is open (on launch, or from Settings / the banner). */
    val showDialog: Boolean = false,
    /** GitHub's "sha256:<hex>" for the chosen APK; null means the in-app install is unavailable. */
    val downloadDigest: String? = null,
    /** 0..100 while the APK downloads inside the app, null otherwise. */
    val downloadProgress: Int? = null,
    val readyToInstall: Boolean = false,
    val isInstalling: Boolean = false,
    val installError: String? = null,
    val latestVersionCode: Long = 0,
)

data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long = 0L,
    val digest: String? = null,
)

enum class ApkVariant {
    UNCOMPRESSED,
    ANDROID7,
    UNIVERSAL,
    /** vivo Origin Island build (separate package); never mixed with the others. */
    VIVO_ORIGIN,
}

@Singleton
class AppUpdateManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences("melodify_updates", Context.MODE_PRIVATE)
    private val feed = BuildConfig.MELODIFY_UPDATE_REPO.takeIf(String::isNotBlank)
        ?.takeUnless { BuildConfig.DEBUG }?.let(::GitHubReleaseFeed)
    private val checking = AtomicBoolean(false)
    private val releaseHttp = OkHttpClient.Builder()
        .connectTimeout(9, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            check(GitHubReleaseFeed.allowedDownload(request.url)) { "unapproved update address" }
            chain.proceed(request)
        }
        .build()

    private val _updateInfo = MutableStateFlow(
        UpdateInfo(
            currentVersion = getCurrentVersion(),
        )
    )
    val updateInfo: StateFlow<UpdateInfo> = _updateInfo.asStateFlow()

    init {
        // A previous update's APK is no longer needed once the app restarts.
        scope.launch { File(context.cacheDir, "updates").deleteRecursively() }
    }

    fun isUncompressedBuild(): Boolean {
        val pref = prefs.getString("preferred_variant", null)
        if (pref != null) {
            return pref.equals("uncompressed", ignoreCase = true) || pref.equals("raw", ignoreCase = true)
        }
        val buildType = runCatching { BuildConfig.BUILD_TYPE }.getOrDefault("")
        return buildType.equals("rawRelease", ignoreCase = true) ||
               buildType.contains("raw", ignoreCase = true) ||
               buildType.contains("uncompressed", ignoreCase = true)
    }

    fun getPreferredVariant(): String? = prefs.getString("preferred_variant", null)

    fun setPreferredVariant(variant: String?) {
        if (variant == null) {
            prefs.edit().remove("preferred_variant").apply()
        } else {
            prefs.edit().putString("preferred_variant", variant).apply()
        }
        checkForUpdate(isSilent = true)
    }

    fun getCurrentVersion(): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "5.0.0"
    } catch (_: Exception) {
        "5.0.0"
    }

    fun checkForUpdate(isSilent: Boolean = false) {
        val configured = feed
        if (configured == null) {
            if (!isSilent) _updateInfo.update { it.copy(message = "No public update channel is configured for this build.") }
            return
        }
        val now = System.currentTimeMillis()
        if (isSilent && now - prefs.getLong("last_attempt", 0) in 0 until CHECK_INTERVAL_MS) return
        if (_updateInfo.value.downloadProgress != null || _updateInfo.value.isInstalling || !checking.compareAndSet(false, true)) return
        prefs.edit().putLong("last_attempt", now).apply()
        _updateInfo.update { it.copy(isChecking = true, message = null) }
        scope.launch {
            try {
                val root = readJson(configured.endpoint, 256 * 1024, allowMissing = true)
                val release = root?.let(configured::parseRelease)
                val manifest = release?.let(configured::manifestAsset)
                val next = if (release != null && manifest != null) {
                    val payload = readJson(manifest.downloadUrl, 32 * 1024, digest = manifest.digest)
                    payload?.let {
                        val current = context.packageManager.getPackageInfo(context.packageName, 0)
                        configured.select(release, it, context.packageName, versionCode(current),
                            Build.SUPPORTED_ABIS.toList(), Build.VERSION.SDK_INT)
                    }
                } else null
                if (next == null || release == null) {
                    _updateInfo.update { it.copy(isUpdateAvailable = false, showDialog = false,
                        message = if (isSilent) null else if (root == null) "No public release has been published."
                        else "No newer compatible update was found.") }
                } else {
                    val dismissed = prefs.getString("dismissed_version", null) == release.tag.removePrefix("v").removePrefix("V")
                    if (_updateInfo.value.latestVersionCode != next.versionCode) downloadedApk = null
                    _updateInfo.update {
                        it.copy(isUpdateAvailable = true, readyToInstall = it.readyToInstall && downloadedApk != null, isDismissed = dismissed, latestVersion = release.tag,
                            latestVersionCode = next.versionCode, releaseNotes = release.notes,
                            releaseUrl = configured.releasePage(release),
                            releaseTitle = release.title, publishedAt = release.publishedAt,
                            downloadUrl = next.asset.downloadUrl, downloadFileName = next.asset.name,
                            downloadDigest = next.asset.digest, downloadSizeBytes = next.asset.sizeBytes,
                            showDialog = !isSilent || !dismissed && it.latestVersion != release.tag,
                            message = null)
                    }
                }
            } catch (_: Exception) {
                _updateInfo.update { it.copy(message = if (isSilent) null else "Couldn’t check GitHub. Try again when you’re online.") }
            } finally {
                _updateInfo.update { it.copy(isChecking = false) }
                checking.set(false)
            }
        }
    }

    private fun readJson(url: String, max: Int, allowMissing: Boolean = false, digest: String? = null): JSONObject? {
        val client = releaseHttp.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()
        val request = Request.Builder().url(url).header("User-Agent", "Melodify-Android")
            .header("Accept", "application/vnd.github+json").build()
        client.newCall(request).execute().use { response ->
            if (allowMissing && response.code == 404) return null
            check(response.isSuccessful) { "HTTP ${response.code}" }
            val input = checkNotNull(response.body).byteStream()
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                check(out.size() + size <= max) { "update metadata too large" }
                out.write(buffer, 0, size)
            }
            val bytes = out.toByteArray()
            if (digest != null) {
                val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                check(digest.equals("sha256:$actual", ignoreCase = true)) { "update metadata checksum mismatch" }
            }
            return JSONObject(bytes.decodeToString())
        }
    }

    @Suppress("DEPRECATION")
    private fun versionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Set<String> {
        val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.signingInfo?.apkContentsSigners
            else info.signatures
        return raw.orEmpty().map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    fun dismissUpdate(version: String) {
        val clean = version.removePrefix("v").removePrefix("V")
        prefs.edit().putString("dismissed_version", clean).apply()
        _updateInfo.update { it.copy(isDismissed = true) }
    }

    /** Settings' "Update Ready" and the banner open the in-app dialog, not the browser. */
    fun openUpdate(context: Context) = showDialog()

    fun showDialog() = _updateInfo.update { it.copy(showDialog = true) }

    fun hideDialog() = _updateInfo.update { it.copy(showDialog = false) }

    /** The release page, for the dialog's GitHub button. */
    fun openReleasePage(context: Context) {
        val targetUrl = _updateInfo.value.releaseUrl.takeIf { it.isNotBlank() } ?: return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) { }
    }

    @Volatile private var activeDownload: okhttp3.Call? = null
    @Volatile private var downloadedApk: File? = null

    /**
     * Update now, as in Metrolist: downloads this build's APK inside the app, checks it against
     * GitHub's SHA-256 and our package name, then hands it to the system installer.
     * A release without a digest (or without an APK for this build) falls back to the browser.
     */
    fun startUpdate(context: Context) {
        val info = _updateInfo.value
        val url = info.downloadUrl
        val fileName = info.downloadFileName
        val digest = info.downloadDigest
        if (fileName == null || url.isNullOrBlank() || digest == null) return openDownload(context)
        // Before Android 8 unknown sources is a global setting the installer prompt checks itself.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            _updateInfo.update { it.copy(installError = "Allow Melodify to install apps, then tap Update again") }
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            return
        }
        if (info.downloadProgress != null || info.isInstalling) return
        if (info.readyToInstall && downloadedApk?.isFile == true) return install()
        _updateInfo.update { it.copy(downloadProgress = 0, installError = null, readyToInstall = false) }
        scope.launch {
            val result = runCatching { download(url, fileName, info.downloadSizeBytes, digest, info.latestVersionCode) }
            val file = result.getOrNull()
            val canceled = activeDownload?.isCanceled() == true
            activeDownload = null
            if (file == null) {
                _updateInfo.update {
                    it.copy(
                        downloadProgress = null,
                        installError = if (canceled) null
                        else "Download failed: ${result.exceptionOrNull()?.message ?: "network error"}",
                    )
                }
            } else {
                downloadedApk = file
                _updateInfo.update { it.copy(downloadProgress = null, readyToInstall = true) }
                install()
            }
        }
    }

    fun cancelDownload() {
        activeDownload?.cancel()
    }

    private fun download(url: String, fileName: String, expectedSize: Long, digest: String, expectedCode: Long): File {
        check(GitHubReleaseFeed.allowedDownload(url) && fileName.matches(Regex("[A-Za-z0-9][A-Za-z0-9._+-]+[.]apk", RegexOption.IGNORE_CASE)))
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach(File::delete)
        val partial = File(dir, "pending-$fileName")
        val output = File(dir, fileName)
        val request = Request.Builder().url(url).header("User-Agent", "Melodify-Android").build()
        val call = releaseHttp.newCall(request).also { activeDownload = it }
        call.execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            val body = checkNotNull(response.body)
            val total = expectedSize.takeIf { it > 0 } ?: body.contentLength()
            check(dir.usableSpace > total + MIN_FREE_SPACE_BYTES) { "not enough storage" }
            var downloaded = 0L
            body.byteStream().use { input ->
                partial.outputStream().buffered().use { target ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        downloaded += count
                        check(expectedSize <= 0 || downloaded <= expectedSize) { "file is larger than the release says" }
                        target.write(buffer, 0, count)
                        if (total > 0) {
                            val progress = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                            _updateInfo.update { if (it.downloadProgress == progress) it else it.copy(downloadProgress = progress) }
                        }
                    }
                }
            }
            check(expectedSize <= 0 || downloaded == expectedSize) { "incomplete download" }
        }
        if (!digestMatches(partial, digest)) {
            partial.delete()
            error("checksum mismatch")
        }
        // A wrong-package APK would install as a second app instead of updating this one.
        // The system installer itself rejects an APK signed with a different key.
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val archive = context.packageManager.getPackageArchiveInfo(partial.absolutePath, flags)
        val current = context.packageManager.getPackageInfo(context.packageName, flags)
        if (archive == null || archive.packageName != context.packageName || versionCode(archive) != expectedCode ||
            versionCode(archive) <= versionCode(current) || signers(archive).isEmpty() || signers(archive) != signers(current)) {
            partial.delete()
            error("APK does not match this installation’s version or signing key")
        }
        check(partial.renameTo(output)) { "could not save the update" }
        return output
    }

    private fun install() {
        val file = downloadedApk?.takeIf { it.isFile } ?: run {
            _updateInfo.update { it.copy(readyToInstall = false) }
            return
        }
        _updateInfo.update { it.copy(isInstalling = true, installError = null) }
        scope.launch {
            val installer = context.packageManager.packageInstaller
            var sessionId = -1
            runCatching {
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(context.packageName)
                    setSize(file.length())
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                    }
                }
                sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    file.inputStream().use { input ->
                        session.openWrite("base.apk", 0, file.length()).use { out ->
                            input.copyTo(out)
                            session.fsync(out)
                        }
                    }
                    // FLAG_MUTABLE: the installer fills in the status extras.
                    val callback = PendingIntent.getBroadcast(
                        context,
                        sessionId,
                        Intent(context, UpdateInstallReceiver::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    )
                    session.commit(callback.intentSender)
                }
            }.onFailure { e ->
                if (sessionId >= 0) runCatching { installer.abandonSession(sessionId) }
                _updateInfo.update { it.copy(isInstalling = false, installError = "Install failed: ${e.message}") }
            }
        }
    }

    /** Called by [UpdateInstallReceiver]; on success Android replaces and restarts the app. */
    internal fun onInstallResult(status: Int, message: String?) {
        _updateInfo.update {
            when (status) {
                PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> it.copy(isInstalling = false)
                else -> it.copy(isInstalling = false, installError = "Install failed" + (message?.let { m -> ": $m" } ?: ""))
            }
        }
    }

    /** Opens this build's APK download in the browser; used when the in-app install can't run. */
    fun openDownload(context: Context) {
        val targetUrl = _updateInfo.value.downloadUrl?.takeIf { it.isNotBlank() }
            ?: return openReleasePage(context)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) { }
    }

    fun isNewerVersion(remote: String, local: String): Boolean {
        if (remote.isBlank() || local.isBlank()) return false
        val cleanRemote = remote.removePrefix("v").removePrefix("V").substringBefore("-")
        val cleanLocal = local.removePrefix("v").removePrefix("V").substringBefore("-")
        if (cleanRemote == cleanLocal) return false

        val rParts = cleanRemote.split(".").mapNotNull { it.toIntOrNull() }
        val cParts = cleanLocal.split(".").mapNotNull { it.toIntOrNull() }

        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }

    companion object {
        private const val CHECK_INTERVAL_MS = 15 * 60 * 1000L
        private const val MIN_FREE_SPACE_BYTES = 16L * 1024 * 1024

        /** [digest] is GitHub's asset digest, "sha256:<64 hex>". Anything else never matches. */
        fun digestMatches(file: File, digest: String): Boolean {
            val expected = digest.takeIf { it.matches(Regex("sha256:[0-9a-fA-F]{64}")) }
                ?.removePrefix("sha256:") ?: return false
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    md.update(buffer, 0, count)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }.equals(expected, ignoreCase = true)
        }

        fun classifyAsset(name: String): ApkVariant {
            val lower = name.lowercase()
            return when {
                lower.contains("vivo") -> ApkVariant.VIVO_ORIGIN
                lower.contains("uncompressed") || lower.contains("-raw") || lower.contains("_raw") -> ApkVariant.UNCOMPRESSED
                lower.contains("android7") || lower.contains("legacy") -> ApkVariant.ANDROID7
                else -> ApkVariant.UNIVERSAL
            }
        }

        fun selectBestAsset(
            assets: List<ReleaseAsset>,
            isUncompressed: Boolean,
            sdkInt: Int,
            isVivoOrigin: Boolean = false,
            isTv: Boolean = false,
        ): ReleaseAsset? {
            // The vivo build is a different package: installing the other APK
            // would add a second app instead of updating, so each build only
            // ever picks from its own pool.
            fun isTvAsset(asset: ReleaseAsset): Boolean =
                Regex("(?:^|[-_])tv(?:[-_.]|$)", RegexOption.IGNORE_CASE).containsMatchIn(asset.name)
            val tvAssets = assets.filter { isTvAsset(it) && it.name.endsWith(".apk", true) && it.downloadUrl.isNotBlank() }
            // A TV update must never replace the remote UI with a phone APK (or vice versa).
            if (isTv) return tvAssets.firstOrNull()
            val apkAssets = assets.filter { !isTvAsset(it) &&
                it.name.endsWith(".apk", ignoreCase = true) && it.downloadUrl.isNotBlank() &&
                    (classifyAsset(it.name) == ApkVariant.VIVO_ORIGIN) == isVivoOrigin
            }
            if (apkAssets.isEmpty()) return null
            if (isVivoOrigin) return apkAssets.first()

            val target = when {
                sdkInt < 29 -> ApkVariant.ANDROID7
                isUncompressed -> ApkVariant.UNCOMPRESSED
                else -> ApkVariant.UNIVERSAL
            }

            // Direct match for target variant, preferring "universal" naming if present
            val matches = apkAssets.filter { classifyAsset(it.name) == target }
            if (matches.isNotEmpty()) {
                return matches.maxByOrNull { asset ->
                    val lower = asset.name.lowercase()
                    when (target) {
                        ApkVariant.UNIVERSAL -> if (lower.contains("universal")) 2 else 1
                        ApkVariant.UNCOMPRESSED -> if (lower.contains("universal")) 2 else 1
                        ApkVariant.ANDROID7 -> if (lower.contains("android7")) 2 else 1
                        ApkVariant.VIVO_ORIGIN -> 1
                    }
                }
            }

            // Fallback hierarchy if target variant was not present in this release:
            return when (target) {
                ApkVariant.UNCOMPRESSED -> {
                    apkAssets.firstOrNull { classifyAsset(it.name) == ApkVariant.UNIVERSAL }
                        ?: apkAssets.firstOrNull { classifyAsset(it.name) == ApkVariant.ANDROID7 }
                        ?: apkAssets.firstOrNull()
                }
                ApkVariant.UNIVERSAL -> {
                    apkAssets.firstOrNull { classifyAsset(it.name) == ApkVariant.UNCOMPRESSED }
                        ?: apkAssets.firstOrNull { classifyAsset(it.name) == ApkVariant.ANDROID7 }
                        ?: apkAssets.firstOrNull()
                }
                ApkVariant.ANDROID7 -> {
                    apkAssets.firstOrNull { classifyAsset(it.name) == ApkVariant.UNIVERSAL }
                        ?: apkAssets.firstOrNull()
                }
                ApkVariant.VIVO_ORIGIN -> apkAssets.firstOrNull()
            }
        }
    }
}
