package com.aniket.melodify.app.data.update

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal data class GitHubRelease(
    val tag: String,
    val title: String,
    val notes: String,
    val publishedAt: String,
    val assets: List<ReleaseAsset>,
)

internal data class ApkUpdate(val versionCode: Long, val asset: ReleaseAsset)

internal class GitHubReleaseFeed(private val repo: String) {
    init { require(repo.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]*/[A-Za-z0-9_.-]+"))) }

    val endpoint = "https://api.github.com/repos/$repo/releases/latest"
    fun releasePage(release: GitHubRelease) = "https://github.com/$repo/releases/tag/${release.tag}"

    fun parseRelease(root: JSONObject): GitHubRelease? {
        if (root.optBoolean("draft", true) || root.optBoolean("prerelease", true)) return null
        val tag = root.optString("tag_name").takeIf { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,99}")) } ?: return null
        val values = root.optJSONArray("assets") ?: return null
        val assets = (0 until minOf(values.length(), 100)).mapNotNull { i ->
            val row = values.optJSONObject(i) ?: return@mapNotNull null
            val name = row.optString("name").takeIf { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,129}")) }
                ?: return@mapNotNull null
            val url = row.optString("browser_download_url")
            val size = row.optLong("size")
            val digest = row.optString("digest").takeIf { DIGEST.matches(it) } ?: return@mapNotNull null
            if (url != "https://github.com/$repo/releases/download/$tag/$name" || size <= 0) return@mapNotNull null
            ReleaseAsset(name, url, size, digest)
        }
        return GitHubRelease(tag, root.optString("name").take(160), root.optString("body").take(24_000),
            root.optString("published_at").take(40), assets)
    }

    fun manifestAsset(release: GitHubRelease): ReleaseAsset? =
        release.assets.singleOrNull { it.name == "melodify-update.json" && it.sizeBytes <= 32_768 }

    fun select(
        release: GitHubRelease, manifest: JSONObject, packageName: String, currentVersionCode: Long,
        supportedAbis: List<String>, sdk: Int,
    ): ApkUpdate? {
        if (manifest.optInt("schema") != 1) return null
        val files = manifest.optJSONArray("apks") ?: return null
        return (0 until minOf(files.length(), 25)).mapNotNull { i ->
            val item = files.optJSONObject(i) ?: return@mapNotNull null
            val code = item.optLong("versionCode")
            val minSdk = item.optInt("minSdk", -1)
            val abi = item.optString("abi")
            if (item.optString("packageName") != packageName || code <= currentVersionCode ||
                minSdk !in 1..sdk || (abi != "universal" && abi !in supportedAbis)) return@mapNotNull null
            val name = item.optString("name")
            val asset = release.assets.singleOrNull {
                it.name == name && name.endsWith(".apk", true) && it.sizeBytes <= 1024L * 1024 * 1024
            } ?: return@mapNotNull null
            val priority = supportedAbis.indexOf(abi).takeIf { it >= 0 } ?: Int.MAX_VALUE
            ApkUpdate(code, asset) to priority
        }.sortedWith(compareByDescending<Pair<ApkUpdate, Int>> { it.first.versionCode }.thenBy { it.second })
            .firstOrNull()?.first
    }

    companion object {
        private val DIGEST = Regex("sha256:[0-9a-fA-F]{64}")
        fun allowedDownload(url: HttpUrl): Boolean = url.isHttps && url.port == 443 &&
            url.username.isEmpty() && url.password.isEmpty() &&
            url.host in setOf("api.github.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
        fun allowedDownload(url: String): Boolean = url.toHttpUrlOrNull()?.let(::allowedDownload) == true
    }
}
