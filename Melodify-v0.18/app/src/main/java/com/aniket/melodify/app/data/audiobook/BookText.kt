package com.aniket.melodify.app.data.audiobook

import java.text.BreakIterator
import java.util.Locale

internal object BookText {
    fun originalLanguage(sample: String, metadata: String?): String {
        val declared = metadata?.let(Locale::forLanguageTag)?.language
        if (!declared.isNullOrBlank() && declared != "und") return declared
        val letters = sample.filter(Char::isLetter)
        if (letters.isEmpty()) return ""
        return when {
            letters.count { it in '\u0980'..'\u09ff' } > letters.length / 3 -> "bn"
            letters.count { it in '\u0900'..'\u097f' } > letters.length / 3 -> "hi"
            else -> ""
        }
    }

    fun paragraphs(raw: String): List<String> = raw.replace("\r\n", "\n")
        .replace('\r', '\n')
        .replace(Regex("\u00AD[ \\t]*\n[ \\t]*"), "")
        .replace("\u00AD", "")
        .split(Regex("\n[\\t ]*\n+"))
        .map { block ->
            block.lineSequence()
                .map(String::trim)
                .filter(String::isNotEmpty)
                .joinToString(" ")
                .replace(Regex("[\\t\\x0B\\u00A0 ]+"), " ")
                .trim()
        }
        .filter(String::isNotBlank)

    fun isReadable(raw: String): Boolean {
        val nonSpace = raw.count { !it.isWhitespace() }
        return raw.count(Char::isLetter) >= 2 &&
            raw.count { it == '\uFFFD' || it.isISOControl() && !it.isWhitespace() } * 8 < nonSpace
    }

    fun chunks(text: String, locale: Locale, max: Int): List<String> {
        require(max >= 2)
        if (text.length <= max) return listOf(text)
        val sentences = BreakIterator.getSentenceInstance(locale).apply { setText(text) }
        val words = BreakIterator.getLineInstance(locale).apply { setText(text) }
        val characters = android.icu.text.BreakIterator.getCharacterInstance(locale).apply { setText(text) }
        return buildList {
            var start = 0
            while (start < text.length) {
                val limit = minOf(text.length, start + max)
                val end = if (limit == text.length) limit else {
                    listOf(sentences.preceding(limit + 1), words.preceding(limit + 1), characters.preceding(limit + 1))
                        .firstOrNull { it > start }
                        ?: throw BookException("A character in this PDF exceeds the voice input limit.")
                }
                text.substring(start, end).trim().takeIf(String::isNotEmpty)?.let(::add)
                start = end
            }
        }
    }
}
