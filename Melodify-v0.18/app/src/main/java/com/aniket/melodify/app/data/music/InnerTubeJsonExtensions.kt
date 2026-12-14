package com.aniket.melodify.app.data.music

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

/** googlevideo tags the Stable-volume variant as `xtags=...drc=1...` (URL-encoded). */
internal fun isDrcAudioUrl(url: String): Boolean {
    val xtags = url.substringAfter("xtags=", "").substringBefore('&')
    if (xtags.isEmpty()) return false
    return runCatching { java.net.URLDecoder.decode(xtags, "UTF-8") }.getOrDefault(xtags).contains("drc=1")
}
internal fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray
internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.int(key: String): Int? = string(key)?.toIntOrNull()
internal fun JsonElement.asObject(): JsonObject? = this as? JsonObject

/**
 * Whether a browse endpoint opens a playlist. Artist pages also have playlist shelves
 * ("Featured on", "Playlists by …") whose items use the same two-row renderer as albums,
 * so they must be told apart by page type rather than by the (localized) shelf heading.
 * Falls back to the "VL" playlist browse id prefix when the page type is missing.
 */
internal fun isPlaylistBrowseEndpoint(browseEndpoint: JsonObject?): Boolean {
    if (browseEndpoint == null) return false
    val pageType = browseEndpoint.obj("browseEndpointContextSupportedConfigs")
        ?.obj("browseEndpointContextMusicConfig")
        ?.string("pageType")
    if (pageType != null) return pageType == "MUSIC_PAGE_TYPE_PLAYLIST"
    return browseEndpoint.string("browseId")?.startsWith("VL") == true
}
internal fun JsonElement.obj(key: String): JsonObject? = (this as? JsonObject)?.obj(key)
internal fun JsonElement.array(key: String): JsonArray? = (this as? JsonObject)?.array(key)
internal fun JsonElement.string(key: String): String? = (this as? JsonObject)?.string(key)
internal fun JsonElement.int(key: String): Int? = (this as? JsonObject)?.int(key)

internal fun collectObjects(element: JsonElement, key: String, output: MutableList<JsonObject>) {
    when (element) {
        is JsonObject -> element.forEach { (name, child) ->
            if (name == key && child is JsonObject) output += child
            collectObjects(child, key, output)
        }
        is JsonArray -> element.forEach { collectObjects(it, key, output) }
        else -> Unit
    }
}

internal fun collectArrays(element: JsonElement, key: String, output: MutableList<JsonArray>) {
    when (element) {
        is JsonObject -> element.forEach { (name, child) ->
            if (name == key && child is JsonArray) output += child
            collectArrays(child, key, output)
        }
        is JsonArray -> element.forEach { collectArrays(it, key, output) }
        else -> Unit
    }
}

internal fun isSuggestionItem(renderer: JsonObject): Boolean {
    val editEndpoints = mutableListOf<JsonObject>()
    collectObjects(renderer, "playlistEditEndpoint", editEndpoints)
    if (editEndpoints.isNotEmpty()) {
        val hasAdd = editEndpoints.any { ep ->
            ep.array("actions")?.any { act ->
                val a = act.asObject()?.string("action").orEmpty()
                a.contains("ACTION_ADD", ignoreCase = true) || a.contains("ADD_VIDEO", ignoreCase = true)
            } == true
        }
        val hasRemove = editEndpoints.any { ep ->
            ep.array("actions")?.any { act ->
                val a = act.asObject()?.string("action").orEmpty()
                a.contains("ACTION_REMOVE", ignoreCase = true) || a.contains("REMOVE_VIDEO", ignoreCase = true)
            } == true
        }
        if (hasAdd && !hasRemove) return true
    }
    return false
}

internal fun isSuggestionShelf(shelf: JsonObject): Boolean {
    val targetId = shelf.string("targetId").orEmpty()
    if (targetId.contains("suggestion", ignoreCase = true)) return true

    val titleText = shelf.obj("title")?.array("runs")?.joinToString("") {
        it.asObject()?.string("text").orEmpty()
    } ?: shelf.obj("title")?.string("simpleText")
      ?: shelf.obj("header")?.obj("musicShelfHeaderRenderer")?.obj("title")?.array("runs")?.joinToString("") {
          it.asObject()?.string("text").orEmpty()
      }
      ?: shelf.obj("header")?.obj("musicShelfHeaderRenderer")?.obj("title")?.string("simpleText")
      ?: shelf.obj("header")?.obj("musicHeaderRenderer")?.obj("title")?.array("runs")?.joinToString("") {
          it.asObject()?.string("text").orEmpty()
      }
    if (!titleText.isNullOrBlank()) {
        val lower = titleText.trim().lowercase()
        if (lower.contains("suggestion") || lower.contains("suggested") ||
            lower.contains("recommend") || lower.contains("vorschl") ||
            lower.contains("empfehl") || lower.contains("sugeren") ||
            lower.contains("sugest") || lower.contains("recommand") ||
            lower.contains("sugger") || lower.contains("aanbevel") ||
            lower.contains("förslag") || lower.contains("forslag") ||
            lower.contains("suosituk") || lower.contains("рекомендац") ||
            lower.contains("öneri") || lower.contains("सुझाव") ||
            lower.contains("建议") || lower.contains("추천") ||
            lower.contains("おすすめ") || lower.contains("اقتراح")
        ) {
            return true
        }
    }
    val bottomEndpoint = shelf.obj("bottomEndpoint")
    if (bottomEndpoint != null) {
        val endpointStr = bottomEndpoint.toString().lowercase()
        if (endpointStr.contains("suggestion") || endpointStr.contains("suggested")) {
            return true
        }
    }
    val contents = shelf.array("contents") ?: shelf.array("items")
    if (contents != null && contents.isNotEmpty()) {
        val songItems = contents.mapNotNull { it.asObject()?.obj("musicResponsiveListItemRenderer") ?: it.asObject() }
            .filter {
                it.obj("playlistItemData") != null ||
                    it.array("flexColumns") != null ||
                    it.obj("playlistEditEndpoint") != null
            }
        if (songItems.isNotEmpty() && songItems.all(::isSuggestionItem)) {
            return true
        }
    }
    return false
}

internal fun songSearchContinuationPayload(root: JsonObject): JsonElement? {
    root.obj("continuationContents")?.obj("musicShelfContinuation")?.let { return it }

    for (key in listOf("onResponseReceivedActions", "onResponseReceivedCommands")) {
        val commands = root.array(key).orEmpty()
        val pages = commands.mapNotNull { command ->
            command.obj("appendContinuationItemsAction")?.array("continuationItems")
        }
        if (pages.isNotEmpty()) return JsonArray(pages.flatten())
    }
    return null
}

internal fun songSearchContinuationToken(payload: JsonElement): String? {
    val entries = payload.array("contents") ?: payload as? JsonArray
    val nextItem = entries?.lastOrNull()?.obj("continuationItemRenderer")
    val nextCommand = nextItem?.obj("continuationEndpoint")?.obj("continuationCommand")
    return nextCommand?.string("token")?.takeIf(String::isNotBlank)
        ?: payload.array("continuations")?.firstNotNullOfOrNull {
            it.obj("nextContinuationData")?.string("continuation")?.takeIf(String::isNotBlank)
        }
}
