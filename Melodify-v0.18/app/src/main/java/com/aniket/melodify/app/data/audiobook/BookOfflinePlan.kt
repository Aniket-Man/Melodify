package com.aniket.melodify.app.data.audiobook

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal enum class OfflinePhase { QUEUED, PREPARING, WAITING, PAUSED, BLOCKED, COMPLETED, CANCELLED }

@Serializable
internal data class BookOfflinePlan(
    val bookId: String,
    val token: String,
    val language: String,
    val voice: String?,
    val chapter: Int?,
    val wifiOnly: Boolean,
    val charging: Boolean,
    val phase: OfflinePhase = OfflinePhase.QUEUED,
    val done: Int = 0,
    val total: Int = 0,
    val problem: String? = null,
)

internal fun offlineIndices(book: Audiobook, chapter: Int?): IntRange =
    if (chapter != null) chapter..chapter
    else (if (book.isPdf) book.firstReadablePage else 0) until book.sectionCount

internal class BookOfflinePlans(context: Context) {
    private val prefs = context.getSharedPreferences("audiobook-offline-plans", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val _plans = MutableStateFlow(prefs.all.mapNotNull { (_, value) ->
        val plan = (value as? String)?.let { runCatching { json.decodeFromString<BookOfflinePlan>(it) }.getOrNull() }
        plan?.let { it.bookId to it }
    }.toMap())
    val plans = _plans.asStateFlow()
    val controls = Mutex()
    val pdfPreparation = Mutex()

    @Synchronized
    fun put(plan: BookOfflinePlan) {
        if (!prefs.edit().putString(plan.bookId, json.encodeToString(BookOfflinePlan.serializer(), plan)).commit()) {
            throw BookException("The offline preparation checkpoint couldn’t be saved.")
        }
        _plans.value = _plans.value + (plan.bookId to plan)
    }

    @Synchronized
    fun update(bookId: String, token: String, transform: (BookOfflinePlan) -> BookOfflinePlan) {
        val current = _plans.value[bookId]?.takeIf { it.token == token } ?: return
        val next = transform(current)
        if (next != current) put(next)
    }

    @Synchronized
    fun remove(bookId: String) {
        if (prefs.edit().remove(bookId).commit()) _plans.value = _plans.value - bookId
    }
}

internal class YieldOfflineNarration : Exception()
