package com.aniket.melodify.app.data.audiobook

import java.util.Locale

/** The 22 scheduled languages are listed even if a selected device/provider lacks a pack. */
internal val scheduledBookLanguages = linkedMapOf(
    "as" to "Assamese", "bn" to "Bengali", "brx" to "Bodo", "doi" to "Dogri",
    "gu" to "Gujarati", "hi" to "Hindi", "kn" to "Kannada", "ks" to "Kashmiri",
    "kok" to "Konkani", "mai" to "Maithili", "ml" to "Malayalam", "mni" to "Manipuri (Meitei)",
    "mr" to "Marathi", "ne" to "Nepali", "or" to "Odia", "pa" to "Punjabi",
    "sa" to "Sanskrit", "sat" to "Santali", "sd" to "Sindhi", "ta" to "Tamil",
    "te" to "Telugu", "ur" to "Urdu",
)
internal val audiobookLanguageTags = listOf("en") + scheduledBookLanguages.keys
internal data class OcrPack(val code: String, val bytes: Long, val sha: String)

private val scanPacks = mapOf(
    "en" to OcrPack("eng", 4113088, "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2"),
    "hi" to OcrPack("hin", 1122751, "4c73ffc59d497c186b19d1e90f5d721d678ea6b2e277b719bee4e2af12271825"),
    "bn" to OcrPack("ben", 855841, "31163084c279aaebd376216f0c3d5c17ad4b5fee8db49dae79c20000b5de5964"),
    "gu" to OcrPack("guj", 1418394, "fa69658614b4946a9afae8853d67e0689838803dfa3d12c2e35ec53ee6f8df34"),
)

internal val audiobookScanTags = scanPacks.keys.toList()
internal fun scanPack(language: String): OcrPack? = scanPacks[narrationLanguageCode(language)]
internal fun narrationLanguageCode(tag: String): String = Locale.forLanguageTag(tag).language
internal fun translationStatus(source: String, target: String, providerSupports: (String) -> Boolean): Boolean {
    val from = narrationLanguageCode(source)
    val to = narrationLanguageCode(target)
    return from.isNotBlank() && to.isNotBlank() && (from == to || providerSupports(from) && providerSupports(to))
}
