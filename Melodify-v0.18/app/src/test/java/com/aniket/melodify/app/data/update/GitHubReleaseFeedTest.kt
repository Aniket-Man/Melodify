package com.aniket.melodify.app.data.update

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GitHubReleaseFeedTest {
    private val repo = "Aniket-Man/Melodify-Releases"
    private val feed = GitHubReleaseFeed(repo)
    private val tag = "v0.24.0"
    private val arm = "Melodify-arm64.apk"
    private val x86 = "Melodify-x86_64.apk"
    private val digest = "sha256:" + "1".repeat(64)

    private fun asset(name: String, owner: String = repo) = JSONObject().put("name", name)
        .put("browser_download_url", "https://github.com/$owner/releases/download/$tag/$name")
        .put("digest", digest).put("size", 4096)

    private fun release(vararg assets: JSONObject) = JSONObject().put("tag_name", tag)
        .put("draft", false).put("prerelease", false).put("assets", JSONArray(assets.toList()))

    private fun item(name: String = arm, version: Int = 62, abi: String = "arm64-v8a",
                     id: String = "com.aniket.melodify", min: Int = 29) =
        JSONObject().put("name", name).put("versionCode", version).put("abi", abi)
            .put("packageName", id).put("minSdk", min)

    private fun manifest(vararg items: JSONObject) = JSONObject().put("schema", 1).put("apks", JSONArray(items.toList()))

    @Test fun supportsBundledVisionModelsWithBoundedDownloads() {
        fun select(size: Long) = feed.select(requireNotNull(feed.parseRelease(release(asset(arm).put("size",size)))),
            manifest(item()),"com.aniket.melodify",61,listOf("arm64-v8a"),35)
        assertNotNull(select(450L * 1024 * 1024))
        assertNotNull(select(1_073_741_824L))
        assertNull(select(1_073_741_825L))
    }

    @Test fun selectsHighestCompatibleVersionAndDeviceAbi() {
        val release = requireNotNull(feed.parseRelease(release(asset(arm), asset(x86), asset("melodify-update.json"))))
        assertNotNull(feed.manifestAsset(release))
        val update = feed.select(release, manifest(item(), item(x86, 64, "x86_64")), "com.aniket.melodify", 61,
            listOf("arm64-v8a", "armeabi-v7a"), 35)
        assertEquals(62L, update?.versionCode)
        assertEquals(arm, update?.asset?.name)
    }

    @Test fun rejectsDowngradesWrongPackageAndUnsupportedAndroid() {
        val release = requireNotNull(feed.parseRelease(release(asset(arm))))
        val devices = listOf("arm64-v8a")
        for (item in listOf(item(version = 61), item(id = "com.aniket.melodify.app"), item(min = 36), item(abi = "x86_64"))) {
            assertNull(feed.select(release, manifest(item), "com.aniket.melodify", 61, devices, 35))
        }
    }

    @Test fun ignoresUnpublishedAndPrereleaseResults() {
        assertNull(feed.parseRelease(release(asset(arm)).put("draft", true)))
        assertNull(feed.parseRelease(release(asset(arm)).put("prerelease", true)))
    }

    @Test fun doesNotTrustOtherReposOrAssetsWithoutChecksums() {
        val release = requireNotNull(feed.parseRelease(release(asset(arm, "other/repo"), asset(x86).put("digest", ""))))
        assertTrue(release.assets.isEmpty())
        assertFalse(GitHubReleaseFeed.allowedDownload("https://github.com.evil.example/archive"))
        assertFalse(GitHubReleaseFeed.allowedDownload("http://github.com/Aniket-Man/Melodify-Releases"))
        assertTrue(GitHubReleaseFeed.allowedDownload("https://release-assets.githubusercontent.com/object"))
    }
}
