package com.aniket.melodify.app.data.hybrid

import java.security.MessageDigest

internal object RecordingLyricsOffsets {
    private const val LIMIT = 200
    private val digestPattern = Regex("[a-f0-9]{64}")
    fun key(recordingIdentity: String): String =
        MessageDigest.getInstance("SHA-256").digest(recordingIdentity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }

    fun decode(encoded: String): Map<String, Long> = encoded.lineSequence()
        .take(LIMIT).mapNotNull { entry ->
            val key = entry.substringBefore(':')
            val value = entry.substringAfter(':', "").toLongOrNull()
            if (!digestPattern.matches(key) || value == null) null else key to value.coerceIn(-10000, 10000)
        }.toMap()

    fun save(encoded: String, key: String, offsetMs: Long): String {
        require(digestPattern.matches(key))
        val current = decode(encoded).toMutableMap()
        current.remove(key)
        return (listOf(key to offsetMs.coerceIn(-10000, 10000)) + current.toList()).take(LIMIT)
            .joinToString("\n") { (id, offset) -> "$id:$offset" }
    }

    fun effective(key: String?, personal: Map<String, Long>, global: Long): Long =
        personal[key] ?: global.coerceIn(-10000, 10000)
}
