package com.aniket.melodify.app.data.audiobook

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

internal object LibriVox {
    // Original English texts. Specific recordings checked against the source and the documented
    // public-domain dedication of these editions. A new catalog ID needs its own rights check.
    // https://commons.wikimedia.org/wiki/File:Alice%27s_Adventures_in_Wonderland,_chapter_1.ogg
    // https://commons.wikimedia.org/wiki/File:Pride_and_Prejudice,_chapter_16,_part_1.ogg
    private data class Edition(val archive: String, val author: String, val year: Int)
    private val editions = mapOf(
        "200" to Edition("alice_in_wonderland_librivox", "Lewis Carroll", 1865),
        "254" to Edition("solo_pride_librivox", "Jane Austen", 1813),
    )
    val ids = editions.keys.toList()

    fun endpoint(id: String) = "https://librivox.org/api/feed/audiobooks/".toHttpUrl().newBuilder()
        .addQueryParameter("id", id)
        .addQueryParameter("extended", "1")
        .addQueryParameter("format", "json")
        .build()

    fun parse(id: String, json: String): Audiobook {
        val edition = editions[id] ?: throw BookException("This edition is unavailable.")
        val archive = edition.archive
        val data = JSONObject(json).optJSONArray("books")?.objects()
            ?.firstOrNull { it.text("id") == id } ?: invalid()
        val authors = data.optJSONArray("authors").objects().map {
            listOf(it.text("first_name"), it.text("last_name")).filter(String::isNotBlank).joinToString(" ")
        }
        if (authors != listOf(edition.author) || data.optInt("copyright_year") != edition.year ||
            data.text("language") != "English" || data.optJSONArray("translators").objects().isNotEmpty() ||
            !archiveUrl(data.text("url_iarchive"), "details", archive)
        ) invalid()
        val sections = data.optJSONArray("sections").objects().sortedBy { it.optInt("section_number", Int.MAX_VALUE) }
            .map { section ->
                val audio = section.text("listen_url")
                val sectionId = section.text("id")
                val title = section.text("title")
                if (title.isBlank() || !sectionId.matches(Regex("[0-9]+")) || !archiveUrl(audio, "download", archive)) invalid()
                BookSection(
                    id = sectionId,
                    title = title,
                    audio = audio,
                    reader = section.optJSONArray("readers").objects()
                        .map { it.text("display_name") }.filter(String::isNotBlank).distinct().joinToString(", "),
                    durationMs = section.seconds("playtime"),
                )
            }
        if (sections.isEmpty() || sections.size != data.optInt("num_sections") ||
            sections.map { it.id }.distinct().size != sections.size || data.text("title").isBlank()
        ) invalid()
        return Audiobook(
            id = "lv-$id",
            title = data.text("title"),
            author = authors.filter(String::isNotBlank).joinToString(", "),
            language = "en",
            sections = sections,
            durationMs = data.seconds("totaltimesecs"),
            sourceUrl = "https://librivox.org/$id",
        )
    }

    fun isArchiveHost(host: String): Boolean = host == "archive.org" || host.endsWith(".archive.org")

    fun approvedAudio(bookId: String, url: String): Boolean {
        val archive = editions[bookId.removePrefix("lv-")]?.archive ?: return false
        return archiveUrl(url, "download", archive)
    }

    private fun archiveUrl(url: String, directory: String, item: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        return parsed.isHttps && parsed.host in setOf("archive.org", "www.archive.org") &&
            parsed.port == 443 && parsed.username.isEmpty() && parsed.password.isEmpty() &&
            parsed.pathSegments.take(2) == listOf(directory, item) &&
            (directory == "details" && parsed.pathSegments.size == 2 ||
                directory == "download" && parsed.pathSegments.size == 3 && parsed.pathSegments.last().endsWith(".mp3", true))
    }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

    private fun JSONObject.text(name: String): String = if (isNull(name)) "" else optString(name).trim()
    private fun JSONObject.seconds(name: String): Long? =
        optLong(name).takeIf { it in 1..4_000_000 }?.times(1000)
    private fun invalid(): Nothing = throw BookException("LibriVox returned an incomplete or unapproved edition.")
}
