package com.aniket.melodify.app.data.hybrid

import java.io.PushbackReader
import java.io.Reader

internal data class ImportedSong(val title: String, val artist: String)

/** Small bounded CSV reader for the app's own Track,Artist exports and Exportify files. */
internal object PlaylistCsv {
    fun read(source: Reader): List<ImportedSong> {
        val reader = PushbackReader(source.buffered(), 1)
        val row = mutableListOf<String>()
        val cell = StringBuilder()
        val songs = mutableListOf<ImportedSong>()
        var title = -1
        var artist = -1
        var headerSeen = false
        var quoted = false
        var closedQuote = false
        var chars = 0
        fun finishCell() {
            require(row.size < 128)
            row += cell.toString().trim()
            cell.setLength(0)
            closedQuote = false
        }
        fun finishRow() {
            finishCell()
            if (row.any(String::isNotBlank)) {
                if (!headerSeen) {
                    val names = row.map { it.removePrefix("\uFEFF").lowercase() }
                    title = names.indexOfFirst { it in setOf("track", "track name", "title", "song") }
                    artist = names.indexOfFirst { it in setOf("artist", "artist name", "artist name(s)", "artists") }
                    require(title >= 0 && artist >= 0)
                    headerSeen = true
                } else {
                    val name = row.getOrNull(title).orEmpty()
                    val by = row.getOrNull(artist).orEmpty()
                    if (name.isNotBlank() && by.isNotBlank()) {
                        require(songs.size < 500)
                        songs += ImportedSong(name.take(300), by.take(300))
                    }
                }
            }
            row.clear()
        }
        while (true) {
            val c = reader.read()
            if (c < 0) break
            require(++chars <= 1_000_000)
            if (chars == 1 && c == 0xFEFF) continue
            when {
                quoted && c == '"'.code -> {
                    val next = reader.read()
                    if (next == '"'.code) { cell.append('"'); chars++ } else {
                        quoted = false
                        closedQuote = true
                        if (next >= 0) reader.unread(next)
                    }
                }
                quoted -> cell.append(c.toChar())
                c == ','.code -> finishCell()
                c == '\n'.code -> finishRow()
                c == '\r'.code -> {
                    finishRow()
                    val next = reader.read()
                    if (next >= 0 && next != '\n'.code) reader.unread(next)
                }
                closedQuote -> require(c == ' '.code || c == '\t'.code)
                c == '"'.code -> { require(cell.isEmpty()); quoted = true }
                else -> cell.append(c.toChar())
            }
            require(cell.length <= 8192)
        }
        require(!quoted)
        if (cell.isNotEmpty() || row.isNotEmpty() || closedQuote) finishRow()
        require(headerSeen)
        return songs
    }
}
