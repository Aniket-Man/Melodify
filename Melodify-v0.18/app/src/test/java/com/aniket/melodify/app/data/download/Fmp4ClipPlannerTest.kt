package com.aniket.melodify.app.data.download

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import org.junit.Test

class Fmp4ClipPlannerTest {

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val size = 8 + payload.size
        out.writeU32(size.toLong())
        out.write(type.toByteArray(Charsets.US_ASCII))
        out.write(payload)
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeU16(value: Int) {
        write((value ushr 8) and 0xFF)
        write(value and 0xFF)
    }

    private fun ByteArrayOutputStream.writeU32(value: Long) {
        for (i in 3 downTo 0) write(((value ushr (i * 8)) and 0xFF).toInt())
    }

    private fun ByteArrayOutputStream.writeU64(value: Long) {
        for (i in 7 downTo 0) write(((value ushr (i * 8)) and 0xFF).toInt())
    }

    private fun ByteArrayOutputStream.writeFullBox(version: Int) {
        write(version)
        write(byteArrayOf(0, 0, 0))
    }

    private fun hdlr(handler: String): ByteArray {
        val payload = ByteArrayOutputStream().apply {
            writeFullBox(0)
            writeU32(0)
            write(handler.toByteArray(Charsets.US_ASCII))
            write(ByteArray(12))
        }
        return box("hdlr", payload.toByteArray())
    }

    private fun mdhd(timescale: Long): ByteArray {
        val payload = ByteArrayOutputStream().apply {
            writeFullBox(0)
            writeU32(0)
            writeU32(0)
            writeU32(timescale)
            writeU32(0)
            write(ByteArray(4))
        }
        return box("mdhd", payload.toByteArray())
    }

    private fun tkhd(trackId: Long): ByteArray {
        val payload = ByteArrayOutputStream().apply {
            writeFullBox(0)
            writeU32(0)
            writeU32(0)
            writeU32(trackId)
            writeU32(0)
            writeU32(0)
        }
        return box("tkhd", payload.toByteArray())
    }

    private fun trak(trackId: Long, timescale: Long, handler: String): ByteArray =
        box("trak", tkhd(trackId) + box("mdia", mdhd(timescale) + hdlr(handler)))

    private fun init(timescale: Long, trackId: Long, audioFirst: Boolean = false): ByteArray {
        val ftyp = box("ftyp", "isom".toByteArray(Charsets.US_ASCII) + ByteArray(8))
        val video = trak(trackId, timescale, "vide")
        val tracks = if (audioFirst) trak(trackId + 1, timescale, "soun") + video else video
        val mvhd = box("mvhd", ByteArray(100))
        return ftyp + box("moov", mvhd + tracks)
    }

    private fun sidxBox(
        trackId: Long,
        timescale: Long,
        earliest: Long,
        firstOffset: Long,
        refs: List<Pair<Long, Long>>,
        version: Int = 0,
        indirectFirst: Boolean = false,
    ): ByteArray {
        val payload = ByteArrayOutputStream().apply {
            writeFullBox(version)
            writeU32(trackId)
            writeU32(timescale)
            if (version == 0) {
                writeU32(earliest)
                writeU32(firstOffset)
            } else {
                writeU64(earliest)
                writeU64(firstOffset)
            }
            writeU16(0)
            writeU16(refs.size)
            refs.forEachIndexed { index, ref ->
                val first = ref.first and 0x7FFFFFFFL
                writeU32(if (index == 0 && indirectFirst) first or 0x80000000L else first)
                writeU32(ref.second)
                writeU32(0x90000000L)
            }
        }
        return box("sidx", payload.toByteArray())
    }

    private fun tfhd(trackId: Long): ByteArray {
        val payload = ByteArrayOutputStream().apply {
            writeFullBox(0)
            writeU32(trackId)
        }
        return box("tfhd", payload.toByteArray())
    }

    private fun tfdt(version: Int, value: Long): ByteArray {
        val payload = ByteArrayOutputStream().apply {
            writeFullBox(version)
            if (version == 0) writeU32(value) else writeU64(value)
        }
        return box("tfdt", payload.toByteArray())
    }

    private fun fragment(
        trackId: Long,
        tfdtVersion: Int,
        decodeTime: Long,
        mdatSize: Int = 24,
        extraTraf: ByteArray = ByteArray(0),
    ): ByteArray {
        val mfhd = box("mfhd", byteArrayOf(0, 0, 0, 0, 0, 0, 0, 1))
        val traf = box("traf", tfhd(trackId) + tfdt(tfdtVersion, decodeTime))
        val moof = box("moof", mfhd + traf + extraTraf)
        return moof + box("mdat", ByteArray(mdatSize))
    }

    private class Fixture(
        val init: ByteArray,
        val sidxBytes: ByteArray,
        val fragments: List<ByteArray>,
        val index: Fmp4StreamIndex,
    ) {
        fun bytesOf(indexes: Iterable<Int>): ByteArray {
            val out = ByteArrayOutputStream()
            for (i in indexes) out.write(fragments[i])
            return out.toByteArray()
        }
    }

    private fun fixture(
        timescale: Long = 1000L,
        decodeTimes: List<Long> = listOf(0L, 5_000L, 10_000L, 15_000L),
        durations: List<Long> = listOf(5_000L, 5_000L, 5_000L, 5_000L),
        tfdtVersion: Int = 0,
        trackId: Long = 1L,
        audioFirst: Boolean = false,
        extraTraf: ByteArray = ByteArray(0),
    ): Fixture {
        val fragments = decodeTimes.indices.map { i ->
            fragment(trackId, tfdtVersion, decodeTimes[i], mdatSize = 24 + i * 8, extraTraf = extraTraf)
        }
        val refs = fragments.indices.map { i -> fragments[i].size.toLong() to durations[i] }
        val sidxBytes = sidxBox(
            trackId = trackId,
            timescale = timescale,
            earliest = decodeTimes.first(),
            firstOffset = 0L,
            refs = refs,
            version = tfdtVersion,
        )
        val initBytes = init(timescale, trackId, audioFirst)
        val index = parseFmp4StreamIndex(initBytes, sidxBytes, baseFileOffset = 2_000L)
        return Fixture(initBytes, sidxBytes, fragments, index!!)
    }

    private fun tfdtValues(bytes: ByteArray): List<Long> {
        val tag = "tfdt".toByteArray(Charsets.US_ASCII)
        val values = ArrayList<Long>()
        var i = 0
        while (i <= bytes.size - tag.size) {
            var matches = true
            for (j in tag.indices) {
                if (bytes[i + j] != tag[j]) {
                    matches = false
                    break
                }
            }
            if (matches) {
                val version = bytes[i + 4].toInt() and 0xFF
                val valueOffset = i + 8
                values += if (version == 1) {
                    readInteger(bytes, valueOffset, 8)
                } else {
                    readInteger(bytes, valueOffset, 4)
                }
                i = valueOffset + if (version == 1) 8 else 4
            } else {
                i++
            }
        }
        return values
    }

    private fun readInteger(bytes: ByteArray, offset: Int, width: Int): Long {
        var result = 0L
        for (i in 0 until width) result = (result shl 8) or (bytes[offset + i].toLong() and 0xFF)
        return result
    }

    @Test
    fun parsesValidByteRangesAndRejectsMalformedOnes() {
        assertThat(parseByteRange("0-739")).isEqualTo(ByteRange(0, 739))
        assertThat(parseByteRange(" 741-1500 ")).isEqualTo(ByteRange(741, 1500))
        assertThat(parseByteRange("0-0")!!.length).isEqualTo(1L)
        assertThat(parseByteRange("741-1500")!!.length).isEqualTo(760L)

        val invalid = listOf(
            null, "", " ", "0", "-1", "0-", "5-4", "a-b", "1-2-3", "bytes=0-1",
            "0--1", "1-9223372036854775807",
        )
        for (raw in invalid) {
            assertThat(parseByteRange(raw)).isNull()
        }
    }

    @Test
    fun parsesInitAndIndexAndResolvesFragmentBaseFromSidxPosition() {
        val timescale = 1000L
        val fragments = listOf(
            fragment(1L, 0, 0L, mdatSize = 24),
            fragment(1L, 0, 5_000L, mdatSize = 32),
        )
        val refs = fragments.map { it.size.toLong() to 5_000L }
        val sidx = sidxBox(1L, timescale, earliest = 0L, firstOffset = 42L, refs = refs)
        val initBytes = init(timescale, trackId = 1L, audioFirst = true)

        val parsed = parseFmp4StreamIndex(initBytes, sidx, baseFileOffset = 2_000L)

        assertThat(parsed).isNotNull()
        assertThat(parsed!!.track.trackId).isEqualTo(1L)
        assertThat(parsed.track.timescale).isEqualTo(timescale)
        assertThat(parsed.sidx.trackId).isEqualTo(1L)
        assertThat(parsed.sidx.earliestPresentationTicks).isEqualTo(0L)
        assertThat(parsed.sidx.firstOffset).isEqualTo(42L)
        assertThat(parsed.sidx.fragmentBaseOffset).isEqualTo(2_000L + sidx.size + 42L)
        assertThat(parsed.sidx.references).containsExactly(SidxReference(fragments[0].size.toLong(), 5_000L),
            SidxReference(fragments[1].size.toLong(), 5_000L)).inOrder()
        assertThat(parsed.totalDurationMs).isEqualTo(10_000L)
    }

    @Test
    fun rejectsMismatchedTrackTimescaleAndIndirectReferences() {
        val timescale = 1000L
        val initBytes = init(timescale, trackId = 1L)
        val refs = listOf(100L to 5_000L)

        val wrongTrack = sidxBox(2L, timescale, 0L, 0L, refs)
        assertThat(parseFmp4StreamIndex(initBytes, wrongTrack, 0L)).isNull()

        val wrongTimescale = sidxBox(1L, 90_000L, 0L, 0L, refs)
        assertThat(parseFmp4StreamIndex(initBytes, wrongTimescale, 0L)).isNull()

        val indirect = sidxBox(1L, timescale, 0L, 0L, refs, indirectFirst = true)
        assertThat(parseFmp4StreamIndex(initBytes, indirect, 0L)).isNull()

        val truncated = sidxBox(1L, timescale, 0L, 0L, refs).copyOfRange(0, 20)
        assertThat(parseFmp4StreamIndex(initBytes, truncated, 0L)).isNull()
    }

    @Test
    fun plansOnlyFragmentsOverlappingTheClipWindowAndClampsTheAnchor() {
        val fx = fixture()
        assertThat(fx.index.totalDurationMs).isEqualTo(20_000L)

        val middle = planFmp4Clip(fx.index, anchorMs = 8_000L, clipDurationMs = 10_000L)!!
        val sidx = fx.index.sidx
        assertThat(middle.anchorMs).isEqualTo(8_000L)
        assertThat(middle.selectedReferences).isEqualTo(sidx.references.subList(1, 4))
        val expectedStart = sidx.fragmentBaseOffset + sidx.references[0].sizeBytes
        val expectedLength = sidx.references.subList(1, 4).sumOf { it.sizeBytes }
        assertThat(middle.selectedRange).isEqualTo(ByteRange(expectedStart, expectedStart + expectedLength - 1L))

        val atEnd = planFmp4Clip(fx.index, anchorMs = 50_000L, clipDurationMs = 10_000L)!!
        assertThat(atEnd.anchorMs).isEqualTo(10_000L)
        assertThat(atEnd.selectedReferences).isEqualTo(sidx.references.subList(2, 4))

        val beforeStart = planFmp4Clip(fx.index, anchorMs = -5_000L, clipDurationMs = 10_000L)!!
        assertThat(beforeStart.anchorMs).isEqualTo(0L)
        assertThat(beforeStart.selectedReferences).isEqualTo(sidx.references.subList(0, 2))
    }

    @Test
    fun planRejectsClipsThatDoNotFitOrExceedTheSourceByteBudget() {
        val fx = fixture()
        assertThat(planFmp4Clip(fx.index, 0L, clipDurationMs = 25_000L)).isNull()
        assertThat(planFmp4Clip(fx.index, 0L, clipDurationMs = 0L)).isNull()

        val oversized = Fmp4StreamIndex(
            track = Mp4TrackInfo(trackId = 1L, timescale = 1000L, durationTicks = 0L),
            sidx = SidxInfo(
                trackId = 1L,
                timescale = 1000L,
                earliestPresentationTicks = 0L,
                firstOffset = 0L,
                references = listOf(SidxReference(MAX_SONG_LOOP_SOURCE_BYTES + 1L, 20_000L)),
                fragmentBaseOffset = 100L,
            ),
        )
        assertThat(planFmp4Clip(oversized, 0L)).isNull()
    }

    @Test
    fun patchRebasesFragmentDecodeTimesAndRebuildsSeekableSidx() {
        val fx = fixture(audioFirst = true)
        val plan = planFmp4Clip(fx.index, anchorMs = 8_000L)!!
        val selected = fx.bytesOf(1..3)
        assertThat(selected.size.toLong()).isEqualTo(plan.selectedRange.length)

        val output = patchFmp4Clip(selected, plan)

        assertThat(output).isNotNull()
        assertThat(output!!.fragmentBytes).isSameInstanceAs(selected)
        assertThat(output.clipStartMs).isEqualTo(3_000L)
        assertThat(tfdtValues(selected)).containsExactly(0L, 5_000L, 10_000L).inOrder()

        val rebuilt = parseSidx(output.sidxBytes, baseFileOffset = fx.init.size.toLong())
        assertThat(rebuilt).isNotNull()
        assertThat(rebuilt!!.trackId).isEqualTo(1L)
        assertThat(rebuilt.timescale).isEqualTo(1000L)
        assertThat(rebuilt.earliestPresentationTicks).isEqualTo(0L)
        assertThat(rebuilt.firstOffset).isEqualTo(0L)
        assertThat(rebuilt.references).isEqualTo(plan.selectedReferences)
        // The rebuilt sidx must point at the byte right after itself: init + sidx + fragments.
        assertThat(rebuilt.fragmentBaseOffset).isEqualTo(fx.init.size.toLong() + output.sidxBytes.size)

        val reparsed = parseFmp4StreamIndex(fx.init, output.sidxBytes, baseFileOffset = fx.init.size.toLong())
        assertThat(reparsed).isNotNull()
        assertThat(reparsed!!.totalDurationMs).isEqualTo(15_000L)
        assertThat(reparsed.track.trackId).isEqualTo(1L)
    }

    @Test
    fun patchRebasesVersionOneDecodeTimesFromANonZeroTimeline() {
        val base = 5_000_000_000L
        val fx = fixture(
            decodeTimes = listOf(base, base + 5_000L, base + 10_000L, base + 15_000L),
            tfdtVersion = 1,
        )
        assertThat(fx.index.totalDurationMs).isEqualTo(base + 20_000L)
        val plan = planFmp4Clip(fx.index, anchorMs = base + 8_000L)!!
        val selected = fx.bytesOf(1..3)

        val output = patchFmp4Clip(selected, plan)

        assertThat(output).isNotNull()
        assertThat(output!!.clipStartMs).isEqualTo(3_000L)
        assertThat(tfdtValues(selected)).containsExactly(0L, 5_000L, 10_000L).inOrder()
        val rebuilt = parseSidx(output.sidxBytes, baseFileOffset = 0L)!!
        assertThat(rebuilt.earliestPresentationTicks).isEqualTo(0L)
        assertThat(rebuilt.references).isEqualTo(plan.selectedReferences)
    }

    @Test
    fun patchOnlyTouchesThePlannedTrackAndRejectsUnusableFragments() {
        val fx = fixture(
            decodeTimes = listOf(0L, 5_000L),
            durations = listOf(5_000L, 5_000L),
            extraTraf = box("traf", tfhd(2L) + tfdt(0, 999_000L)),
        )
        val plan = planFmp4Clip(fx.index, anchorMs = 0L)!!
        val selected = fx.bytesOf(0..1)

        val output = patchFmp4Clip(selected, plan)

        assertThat(output).isNotNull()
        assertThat(output!!.clipStartMs).isEqualTo(0L)
        assertThat(tfdtValues(selected)).containsExactly(0L, 999_000L, 5_000L, 999_000L).inOrder()

        val pristine = fx.bytesOf(0..1)
        assertThat(patchFmp4Clip(pristine.copyOf(pristine.size - 1), plan)).isNull()
        assertThat(patchFmp4Clip(ByteArray(plan.selectedRange.length.toInt()), plan)).isNull()
    }

    @Test
    fun patchRejectsSelectedFragmentWithoutTargetTrackTfdt() {
        val first = fragment(1L, 0, 0L)
        val mfhd = box("mfhd", byteArrayOf(0, 0, 0, 0, 0, 0, 0, 1))
        val missingTfdt = box("moof", mfhd + box("traf", tfhd(1L))) + box("mdat", ByteArray(24))
        val sidx = sidxBox(
            trackId = 1L,
            timescale = 1000L,
            earliest = 0L,
            firstOffset = 0L,
            refs = listOf(first.size.toLong() to 5_000L, missingTfdt.size.toLong() to 5_000L),
        )
        val initBytes = init(1000L, trackId = 1L)
        val index = parseFmp4StreamIndex(initBytes, sidx, 0L)!!
        val plan = planFmp4Clip(index, anchorMs = 0L, clipDurationMs = 10_000L)!!

        assertThat(patchFmp4Clip(first + missingTfdt, plan)).isNull()
    }
}
