package com.aniket.melodify.app.data.audiobook

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal object LibriVox {
    // Original English texts. Specific recordings checked against the source and the documented
    // public-domain dedication of these editions. A new catalog ID needs its own rights check.
    // https://commons.wikimedia.org/wiki/File:Alice%27s_Adventures_in_Wonderland,_chapter_1.ogg
    // https://commons.wikimedia.org/wiki/File:Pride_and_Prejudice,_chapter_16,_part_1.ogg
    private data class Edition(val archive: String, val author: String, val year: Int)
    private val editions = mapOf(
        "200" to Edition("alice_in_wonderland_librivox", "Lewis Carroll", 1865),
        "254" to Edition("solo_pride_librivox", "Jane Austen", 1813),
        "140" to Edition("A_Christmas_Carol", "Charles Dickens", 1843),
        "332" to Edition("wizard_of_oz", "L. Frank Baum", 1900),
        "4135" to Edition("adventures_sherlock_holmes_rg_librivox", "Sir Arthur Conan Doyle", 1892),
        "449" to Edition("treasureisland_librivox", "Robert Louis Stevenson", 1883),
        "56" to Edition("secret_garden_librivox", "Frances Hodgson Burnett", 1909),
        "5618" to Edition("timemachine_sjm_librivox", "H. G. Wells", 1895),
        "175" to Edition("littleprincess_librivox", "Frances Hodgson Burnett", 1905),
        "443" to Edition("looking-glass_librivox", "Lewis Carroll", 1872),
        "620" to Edition("0_sense_and_sensibility_librivox", "Jane Austen", 1811),
        "661" to Edition("persuasion_0708_librivox", "Jane Austen", 1818),
        "6987" to Edition("invisibleman_1209_librivox_cb", "H. G. Wells", 1897),
    )
    val ids = editions.keys.toList()
    val starterIds = setOf("200", "254", "140", "332", "4135", "449", "56", "5618")

    // Fixed, vetted Archive item IDs only; never use arbitrary art URLs from the feed.
    fun coverUrl(bookId: String): String? =
        editions[bookId.removePrefix("lv-")]?.takeIf { bookId.startsWith("lv-") }
            ?.let { "https://archive.org/services/img/${it.archive}" }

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
            synopsis = data.text("description")
                .replace(Regex("<[^>]+>"), " ")
                .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&nbsp;", " ").replace(Regex("\\s+"), " ").trim()
                .take(1_200).takeIf(String::isNotBlank),
        )
    }

    fun browseEndpoint(offset: Int, limit: Int, field: CatalogField, query: String) =
        "https://librivox.org/api/feed/audiobooks/".toHttpUrl().newBuilder()
            .addQueryParameter("format", "json").addQueryParameter("sort_order", "asc")
            .addQueryParameter("limit", limit.toString()).addQueryParameter("offset", offset.toString())
            .apply {
                if (field == CatalogField.AUTHOR) addQueryParameter("coverart", "1")
                if (field != CatalogField.BROWSE && query.isNotBlank()) {
                    addQueryParameter(field.name.lowercase(Locale.ROOT),
                        if (field == CatalogField.TITLE) "^${query.trimStart('^')}" else query)
                }
            }.build()

    fun parseListing(payload: String): Pair<List<CatalogEdition>, Int> {
        val rows = JSONObject(payload).optJSONArray("books") ?: invalid()
        return rows.objects().mapNotNull { row ->
            val id = row.text("id").takeIf { it.matches(catalogId) } ?: return@mapNotNull null
            val title = row.text("title").take(400).takeIf(String::isNotBlank) ?: return@mapNotNull null
            val cover = sequenceOf(row.text("coverart_thumbnail"), row.text("coverart_jpg"))
                .mapNotNull(::authorCoverUrl).firstOrNull()
            CatalogEdition(id, title, row.authorNames(), row.text("language").take(80), officialProject(row, id), cover)
        } to rows.length()
    }

    private fun authorCoverUrl(raw: String): String? {
        val url = raw.toHttpUrlOrNull() ?: return null
        val trusted = url.host == "librivox.org" || url.host.endsWith(".librivox.org") || isArchiveHost(url.host)
        if (!trusted || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.port != (if (url.isHttps) 443 else 80)
        ) return null
        return url.newBuilder().scheme("https").port(443).build().toString()
    }

    fun approvedEdition(id: String): Boolean = id in editions

    private val catalogId = Regex("[0-9]{1,10}")

    private fun JSONObject.authorNames(): String = optJSONArray("authors").objects().map {
        listOf(it.text("first_name"), it.text("last_name")).filter(String::isNotBlank).joinToString(" ")
    }.filter(String::isNotBlank).distinct().joinToString(", ").take(400)

    private fun officialProject(row: JSONObject, id: String): String {
        val url = row.text("url_librivox").toHttpUrlOrNull()
        return if (url != null && url.host == "librivox.org" && url.username.isEmpty() && url.password.isEmpty() &&
            url.port == (if (url.isHttps) 443 else 80)
        ) url.newBuilder().scheme("https").port(443).build().toString() else "https://librivox.org/$id"
    }

    fun isArchiveHost(host: String): Boolean = host == "archive.org" || host.endsWith(".archive.org")

    fun approvedAudio(book: Audiobook, url: String): Boolean {
        if (book.isPdf || !book.id.startsWith("lv-")) return false
        val archive = editions[book.id.removePrefix("lv-")]?.archive ?: return false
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
