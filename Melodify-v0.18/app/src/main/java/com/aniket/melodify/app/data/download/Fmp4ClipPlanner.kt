package com.aniket.melodify.app.data.download

/** Bounded source bytes fetched for one song loop before Media3 trims and transcodes it. */
internal const val MAX_SONG_LOOP_SOURCE_BYTES = 24L * 1024 * 1024

internal data class ByteRange(val start: Long, val endInclusive: Long) {
    val length: Long get() = endInclusive - start + 1
}

internal fun parseByteRange(raw: String?): ByteRange? {
    val value = raw?.trim().orEmpty()
    val dash = value.indexOf('-')
    if (dash <= 0 || dash != value.lastIndexOf('-')) return null
    val start = value.substring(0, dash).toLongOrNull() ?: return null
    val end = value.substring(dash + 1).toLongOrNull() ?: return null
    if (start < 0L || end < start || end == Long.MAX_VALUE) return null
    return ByteRange(start, end)
}

internal data class Mp4TrackInfo(
    val trackId: Long,
    val timescale: Long,
    val durationTicks: Long,
)

internal data class SidxReference(
    val sizeBytes: Long,
    val durationTicks: Long,
)

internal data class SidxInfo(
    val trackId: Long,
    val timescale: Long,
    val earliestPresentationTicks: Long,
    val firstOffset: Long,
    val references: List<SidxReference>,
    /** Absolute byte offset of the first referenced fragment in the source stream. */
    val fragmentBaseOffset: Long,
)

/** Init and segment-index metadata needed to read the timeline of a YouTube DASH video stream. */
internal data class Fmp4StreamIndex(
    val track: Mp4TrackInfo,
    val sidx: SidxInfo,
) {
    val totalDurationMs: Long = run {
        var ticks = sidx.earliestPresentationTicks
        for (ref in sidx.references) {
            ticks += ref.durationTicks
            if (ticks < 0L) return@run 0L
        }
        ticksToMs(ticks, sidx.timescale)
    }
}

internal data class Fmp4ClipPlan(
    val trackId: Long,
    val timescale: Long,
    val anchorMs: Long,
    val selectedReferences: List<SidxReference>,
    /** Absolute byte range covering the selected references in the source stream. */
    val selectedRange: ByteRange,
)

internal data class Fmp4ClipOutput(
    val sidxBytes: ByteArray,
    val fragmentBytes: ByteArray,
    /** Start of the requested clip in the rebased temp file timeline. */
    val clipStartMs: Long,
)

internal fun parseFmp4StreamIndex(
    initBytes: ByteArray,
    indexBytes: ByteArray,
    baseFileOffset: Long,
): Fmp4StreamIndex? {
    val track = parseInitTrack(initBytes) ?: return null
    val sidx = parseSidx(indexBytes, baseFileOffset) ?: return null
    if (sidx.trackId != track.trackId || sidx.timescale != track.timescale) return null
    return Fmp4StreamIndex(track, sidx)
}

internal fun parseSidx(bytes: ByteArray, baseFileOffset: Long = 0L): SidxInfo? {
    if (baseFileOffset < 0L) return null
    val boxes = scanBoxes(bytes, 0, bytes.size) ?: return null
    for (box in boxes) {
        if (box.type != "sidx") continue
        parseSidxBox(bytes, box, baseFileOffset)?.let { return it }
    }
    return null
}

internal fun planFmp4Clip(
    index: Fmp4StreamIndex,
    anchorMs: Long,
    clipDurationMs: Long = 10_000L,
    maxSourceBytes: Long = MAX_SONG_LOOP_SOURCE_BYTES,
): Fmp4ClipPlan? {
    val sidx = index.sidx
    val timescale = sidx.timescale
    if (clipDurationMs <= 0L || timescale <= 0L) return null
    val totalMs = index.totalDurationMs
    if (totalMs < clipDurationMs) return null
    val anchor = anchorMs.coerceIn(0L, totalMs - clipDurationMs)
    val startTicks = msToTicks(anchor, timescale)
    val endTicks = msToTicks(anchor + clipDurationMs, timescale)
    if (endTicks <= startTicks) return null

    var firstIndex = -1
    var lastIndex = -1
    var firstStartTicks = 0L
    var selectedBytes = 0L
    var refStartTicks = sidx.earliestPresentationTicks
    for ((i, ref) in sidx.references.withIndex()) {
        val refEndTicks = refStartTicks + ref.durationTicks
        if (refEndTicks > startTicks && refStartTicks < endTicks) {
            if (firstIndex < 0) {
                firstIndex = i
                firstStartTicks = refStartTicks
            }
            lastIndex = i
            selectedBytes += ref.sizeBytes
            if (selectedBytes > maxSourceBytes.coerceIn(1L, 64L*1024*1024)) return null
        }
        refStartTicks = refEndTicks
    }
    if (firstIndex < 0 || lastIndex < firstIndex || selectedBytes <= 0L) return null

    var rangeStart = sidx.fragmentBaseOffset
    for (i in 0 until firstIndex) {
        rangeStart += sidx.references[i].sizeBytes
    }
    if (rangeStart < 0L) return null
    val rangeEnd = rangeStart + selectedBytes - 1L
    if (rangeEnd < rangeStart) return null

    val selected = sidx.references.subList(firstIndex, lastIndex + 1).toList()
    var selectedEndTicks = firstStartTicks
    for (ref in selected) selectedEndTicks += ref.durationTicks
    if (selectedEndTicks < endTicks) return null

    return Fmp4ClipPlan(
        trackId = sidx.trackId,
        timescale = timescale,
        anchorMs = anchor,
        selectedReferences = selected,
        selectedRange = ByteRange(rangeStart, rangeEnd),
    )
}

/**
 * Rebases `tfdt` decode times into a fresh timeline and rebuilds a `sidx` that starts
 * immediately before the first selected fragment. Media3 marks a fragment stream
 * unseekable when its first `moof`/`mdat` arrives before any `sidx`. The downloaded
 * [selectedBytes] array is patched in place.
 */
internal fun patchFmp4Clip(selectedBytes: ByteArray, plan: Fmp4ClipPlan): Fmp4ClipOutput? {
    if (selectedBytes.isEmpty() || selectedBytes.size.toLong() != plan.selectedRange.length) return null
    if (plan.selectedReferences.isEmpty() || plan.selectedReferences.size > 0xFFFF) return null
    if (plan.timescale <= 0L || plan.trackId <= 0L) return null
    val topBoxes = scanBoxes(selectedBytes, 0, selectedBytes.size) ?: return null

    val moofOffsetsWithTfdt = HashSet<Long>()
    val locations = ArrayList<TfdtLocation>()
    for (box in topBoxes) {
        if (box.type != "moof") continue
        val moofChildren = scanBoxes(selectedBytes, box.payloadOffset, box.endOffset) ?: return null
        var hasTargetTfdt = false
        for (traf in moofChildren) {
            if (traf.type != "traf") continue
            val trafChildren = scanBoxes(selectedBytes, traf.payloadOffset, traf.endOffset) ?: return null
            val tfhd = trafChildren.firstOrNull { it.type == "tfhd" } ?: continue
            if (tfhd.payloadSize < 8) continue
            val trackId = u32(selectedBytes, tfhd.payloadOffset + 4)
            if (trackId != plan.trackId) continue
            for (child in trafChildren) {
                if (child.type != "tfdt") continue
                if (child.payloadSize < 8) return null
                val version = selectedBytes[child.payloadOffset].toInt() and 0xFF
                val valueOffset = child.payloadOffset + 4
                val value = when (version) {
                    0 -> u32(selectedBytes, valueOffset)
                    1 -> {
                        if (child.payloadSize < 12) return null
                        be64(selectedBytes, valueOffset)
                    }
                    else -> return null
                }
                if (value < 0L) return null
                locations += TfdtLocation(valueOffset, version, value)
                hasTargetTfdt = true
            }
        }
        if (hasTargetTfdt) moofOffsetsWithTfdt += box.offset.toLong()
    }
    if (locations.isEmpty()) return null

    // Rebase against the first selected fragment's decode time, so the clip's first
    // sample and the rebuilt sidx both start at zero.
    val baseTicks = locations.minOf { it.valueTicks }
    if (baseTicks < 0L) return null
    val anchorTicks = msToTicks(plan.anchorMs, plan.timescale)
    for (location in locations) {
        val rebased = location.valueTicks - baseTicks
        if (rebased < 0L) return null
        when (location.version) {
            0 -> {
                if (rebased > 0xFFFFFFFFL) return null
                writeBe32(selectedBytes, location.valueOffset, rebased.toInt())
            }
            1 -> writeBe64(selectedBytes, location.valueOffset, rebased)
        }
    }

    var cursorTicks = 0L
    var relativeOffset = 0L
    val fragments = ArrayList<Fmp4IndexBuilder.FragmentInfo>(plan.selectedReferences.size)
    for (ref in plan.selectedReferences) {
        if (ref.sizeBytes !in 1L..0x7FFFFFFFL || ref.durationTicks !in 1L..0xFFFFFFFFL) return null
        if (relativeOffset !in moofOffsetsWithTfdt || ref.sizeBytes > selectedBytes.size - relativeOffset) return null
        fragments += Fmp4IndexBuilder.FragmentInfo(
            time = cursorTicks,
            duration = ref.durationTicks,
            moofOffset = relativeOffset,
            totalSize = ref.sizeBytes,
        )
        cursorTicks += ref.durationTicks
        relativeOffset += ref.sizeBytes
    }
    if (relativeOffset != selectedBytes.size.toLong()) return null

    val sidxBytes = Fmp4IndexBuilder.buildSidxBox(
        trackId = plan.trackId,
        timescale = plan.timescale,
        earliestPresentationTime = 0L,
        fragments = fragments,
    )
    return Fmp4ClipOutput(
        sidxBytes = sidxBytes,
        fragmentBytes = selectedBytes,
        clipStartMs = ticksToMs((anchorTicks - baseTicks).coerceAtLeast(0L), plan.timescale),
    )
}

private data class TfdtLocation(val valueOffset: Int, val version: Int, val valueTicks: Long)

private data class Mp4Box(val type: String, val offset: Int, val size: Int, val headerSize: Int) {
    val payloadOffset: Int get() = offset + headerSize
    val payloadSize: Int get() = size - headerSize
    val endOffset: Int get() = offset + size
}

private fun scanBoxes(bytes: ByteArray, start: Int, end: Int): List<Mp4Box>? {
    if (start < 0 || end > bytes.size || start > end) return null
    val boxes = ArrayList<Mp4Box>()
    var pos = start
    while (pos < end) {
        if (end - pos < 8) return null
        val size32 = be32(bytes, pos).toLong() and 0xFFFFFFFFL
        val type = String(bytes, pos + 4, 4, Charsets.US_ASCII)
        var headerSize = 8
        var boxSize = size32
        if (size32 == 1L) {
            if (end - pos < 16) return null
            boxSize = be64(bytes, pos + 8)
            headerSize = 16
        } else if (size32 == 0L) {
            boxSize = (end - pos).toLong()
        }
        if (boxSize < headerSize || boxSize > (end - pos).toLong()) return null
        boxes += Mp4Box(type, pos, boxSize.toInt(), headerSize)
        pos += boxSize.toInt()
    }
    return boxes
}

private fun parseInitTrack(bytes: ByteArray): Mp4TrackInfo? {
    val top = scanBoxes(bytes, 0, bytes.size) ?: return null
    val moov = top.firstOrNull { it.type == "moov" } ?: return null
    val moovChildren = scanBoxes(bytes, moov.payloadOffset, moov.endOffset) ?: return null
    var firstTrack: Mp4TrackInfo? = null
    for (trak in moovChildren) {
        if (trak.type != "trak") continue
        val parsed = parseTrack(bytes, trak) ?: continue
        if (parsed.second) return parsed.first
        if (firstTrack == null) firstTrack = parsed.first
    }
    return firstTrack
}

/** Returns the track metadata plus whether its handler is `vide`. */
private fun parseTrack(bytes: ByteArray, trak: Mp4Box): Pair<Mp4TrackInfo, Boolean>? {
    val children = scanBoxes(bytes, trak.payloadOffset, trak.endOffset) ?: return null
    val tkhd = children.firstOrNull { it.type == "tkhd" } ?: return null
    val trackId = parseTkhdTrackId(bytes, tkhd) ?: return null
    val mdia = children.firstOrNull { it.type == "mdia" } ?: return null
    val mdiaChildren = scanBoxes(bytes, mdia.payloadOffset, mdia.endOffset) ?: return null
    val mdhd = mdiaChildren.firstOrNull { it.type == "mdhd" } ?: return null
    val (timescale, duration) = parseMdhd(bytes, mdhd) ?: return null
    if (trackId <= 0L || timescale <= 0L) return null
    val hdlr = mdiaChildren.firstOrNull { it.type == "hdlr" }
    val isVideo = hdlr != null && hdlr.payloadSize >= 12 &&
        String(bytes, hdlr.payloadOffset + 8, 4, Charsets.US_ASCII) == "vide"
    return Mp4TrackInfo(trackId, timescale, duration) to isVideo
}

private fun parseTkhdTrackId(bytes: ByteArray, box: Mp4Box): Long? {
    val p = box.payloadOffset
    if (box.payloadSize < 4) return null
    return when (bytes[p].toInt() and 0xFF) {
        0 -> if (box.payloadSize >= 16) u32(bytes, p + 12) else null
        1 -> if (box.payloadSize >= 24) u32(bytes, p + 20) else null
        else -> null
    }
}

private fun parseMdhd(bytes: ByteArray, box: Mp4Box): Pair<Long, Long>? {
    val p = box.payloadOffset
    if (box.payloadSize < 4) return null
    return when (bytes[p].toInt() and 0xFF) {
        0 -> if (box.payloadSize >= 20) u32(bytes, p + 12) to u32(bytes, p + 16) else null
        1 -> if (box.payloadSize >= 32) u32(bytes, p + 20) to be64(bytes, p + 24) else null
        else -> null
    }
}

private fun parseSidxBox(bytes: ByteArray, box: Mp4Box, baseFileOffset: Long): SidxInfo? {
    val p = box.payloadOffset
    if (box.payloadSize < 24) return null
    val version = bytes[p].toInt() and 0xFF
    if (version != 0 && version != 1) return null
    var cursor = p + 4
    val trackId = u32(bytes, cursor)
    cursor += 4
    val timescale = u32(bytes, cursor)
    cursor += 4
    if (trackId <= 0L || timescale <= 0L) return null
    val width = if (version == 0) 4 else 8
    if (cursor + width * 2 + 4 > box.endOffset) return null
    val earliest = if (version == 0) u32(bytes, cursor) else be64(bytes, cursor)
    cursor += width
    val firstOffset = if (version == 0) u32(bytes, cursor) else be64(bytes, cursor)
    cursor += width
    if (earliest < 0L || firstOffset < 0L) return null
    cursor += 2
    val referenceCount = ((bytes[cursor].toInt() and 0xFF) shl 8) or
        (bytes[cursor + 1].toInt() and 0xFF)
    cursor += 2
    if (referenceCount <= 0 || referenceCount > (box.endOffset - cursor) / 12) return null
    val references = ArrayList<SidxReference>(referenceCount)
    for (i in 0 until referenceCount) {
        val firstInt = be32(bytes, cursor)
        if ((firstInt and Int.MIN_VALUE) != 0) return null
        val size = firstInt.toLong() and 0x7FFFFFFFL
        val duration = u32(bytes, cursor + 4)
        if (size <= 0L || duration <= 0L) return null
        references += SidxReference(size, duration)
        cursor += 12
    }
    val absoluteBoxEnd = baseFileOffset + box.endOffset.toLong()
    val fragmentBase = absoluteBoxEnd + firstOffset
    if (absoluteBoxEnd < 0L || fragmentBase < absoluteBoxEnd) return null
    return SidxInfo(
        trackId = trackId,
        timescale = timescale,
        earliestPresentationTicks = earliest,
        firstOffset = firstOffset,
        references = references,
        fragmentBaseOffset = fragmentBase,
    )
}

private fun ticksToMs(ticks: Long, timescale: Long): Long {
    if (timescale <= 0L) return 0L
    val seconds = ticks / timescale
    val remainder = ticks % timescale
    return seconds * 1000L + remainder * 1000L / timescale
}

private fun msToTicks(ms: Long, timescale: Long): Long {
    if (timescale <= 0L || ms < 0L) return 0L
    val seconds = ms / 1000L
    val millis = ms % 1000L
    return seconds * timescale + millis * timescale / 1000L
}

private fun be32(bytes: ByteArray, offset: Int): Int =
    ((bytes[offset].toInt() and 0xFF) shl 24) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
        ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
        (bytes[offset + 3].toInt() and 0xFF)

private fun u32(bytes: ByteArray, offset: Int): Long = be32(bytes, offset).toLong() and 0xFFFFFFFFL

private fun be64(bytes: ByteArray, offset: Int): Long {
    var value = 0L
    for (i in 0 until 8) {
        value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
    }
    return value
}

private fun writeBe32(bytes: ByteArray, offset: Int, value: Int) {
    bytes[offset] = (value ushr 24).toByte()
    bytes[offset + 1] = (value ushr 16).toByte()
    bytes[offset + 2] = (value ushr 8).toByte()
    bytes[offset + 3] = value.toByte()
}

private fun writeBe64(bytes: ByteArray, offset: Int, value: Long) {
    for (i in 0 until 8) {
        bytes[offset + i] = (value ushr ((7 - i) * 8)).toByte()
    }
}
