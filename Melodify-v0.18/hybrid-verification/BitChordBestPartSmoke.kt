// From BitChord ReplayBestPartTest.kt, adapted to run as a standalone test.
package com.aniket.melodify.app.data.hybrid.bestpart

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Pins where the Replay year story starts each song: the bump in YouTube's
 * "Most replayed" curve, else the chorus in the lyrics, else a fixed point.
 */
internal class ReplayBestPartTest {

    /** A four-minute song in YouTube's hundred equal segments. */
    private val segment = 2_400L

    /**
     * How a real curve looks: hot at the very start, sagging as people drift
     * off, with the chorus standing up out of the sag at [bumpFrom]..[bumpTo].
     */
    private fun decaying(bumpFrom: Int? = null, bumpTo: Int? = null): Heatmap = Heatmap(
        segment,
        List(100) { i ->
            val base = if (i == 0) 1f else 0.6f - 0.003f * i
            val bump = if (bumpFrom != null && bumpTo != null && i in bumpFrom..bumpTo) 0.25f else 0f
            base + bump
        },
    )

    private fun nextAnswer(markers: List<Float>, type: String = "MARKER_TYPE_HEATMAP"): JsonObject =
        buildJsonObject {
            putJsonObject("frameworkUpdates") {
                putJsonObject("entityBatchUpdate") {
                    putJsonArray("mutations") {
                        // A chapters entity first: it is the same shape and must be skipped.
                        addJsonObject {
                            putJsonObject("payload") {
                                putJsonObject("macroMarkersListEntity") {
                                    putJsonObject("markersList") {
                                        put("markerType", "MARKER_TYPE_CHAPTERS")
                                        putJsonArray("markers") {}
                                    }
                                }
                            }
                        }
                        addJsonObject {
                            putJsonObject("payload") {
                                putJsonObject("macroMarkersListEntity") {
                                    putJsonObject("markersList") {
                                        put("markerType", type)
                                        putJsonArray("markers") {
                                            markers.forEachIndexed { i, heat ->
                                                addJsonObject {
                                                    put("startMillis", (i * segment).toString())
                                                    put("durationMillis", segment.toString())
                                                    put("intensityScoreNormalized", heat)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

    fun theHeatMarkersAreReadOutOfTheNextAnswer() {
        val heat = BestPart.parseHeatmap(nextAnswer(decaying(40, 50).intensity))
        assertNotNull(heat)
        assertEquals(segment, heat!!.segmentMs)
        assertEquals(100, heat.intensity.size)
        assertEquals(1f, heat.intensity[0])
    }

    fun anAnswerWithoutHeatMarkersHasNoCurve() {
        assertNull(BestPart.parseHeatmap(nextAnswer(decaying().intensity, type = "MARKER_TYPE_CHAPTERS")))
        assertNull(BestPart.parseHeatmap(buildJsonObject { put("contents", "nothing") }))
    }

    fun aVideoWithTooFewMarkersHasNoCurve() {
        assertNull(BestPart.parseHeatmap(nextAnswer(List(6) { 0.5f })))
    }

    fun theChorusBumpWinsOverTheHotOpening() {
        val start = BestPart.peakMs(decaying(40, 50), durationMs = 240_000)
        assertNotNull(start)
        // Where the bump starts climbing, not its middle and not the opening.
        assertTrue("started at $start", start!! in 38 * segment..41 * segment)
    }

    fun aFlatCurveHasNoBestPart() {
        assertNull(BestPart.peakMs(Heatmap(segment, List(100) { 0.4f }), durationMs = 240_000))
    }

    fun aShortSongHasNoBestPart() {
        assertNull(BestPart.peakMs(decaying(40, 50), durationMs = 50_000))
    }

    fun aBumpInTheLastHalfMinuteDoesNotCount() {
        // 97..99 is the final seven seconds of a four-minute song.
        assertNull(BestPart.peakMs(decaying(97, 99), durationMs = 240_000))
    }

    private val lyrics = listOf(
        BestPartLyric(10_000, "Woke up early in the morning"),
        BestPartLyric(14_000, "Coffee on the window sill"),
        BestPartLyric(18_000, "Every road is getting longer"),
        BestPartLyric(22_000, ""),
        BestPartLyric(30_000, "Hold on to me"),
        BestPartLyric(34_000, "Never let go"),
        BestPartLyric(50_000, "Streetlights humming out of tune"),
        BestPartLyric(54_000, "Somebody singing on the bus"),
        BestPartLyric(70_000, "Hold on to me"),
        BestPartLyric(74_000, "Never let go"),
        BestPartLyric(110_000, "Hold on, to me!"),
        BestPartLyric(114_000, "Never let go"),
    )

    fun theChorusIsWhereTheMostRepeatedLinesFirstCome() {
        assertEquals(30_000L, BestPart.chorusMs(lyrics, durationMs = 180_000))
    }

    fun wordsThatNeverRepeatHaveNoChorus() {
        val verses = lyrics.filterNot { it.text.contains("Hold") || it.text.contains("Never") }
        assertNull(BestPart.chorusMs(verses, durationMs = 180_000))
    }

    fun theStartIsPulledBackToALineBeginning() {
        // The earlier line is preferred over a slightly nearer later one.
        assertEquals(94_950L, BestPart.snap(96_000, listOf(95_200, 96_500)))
        // No line nearby: a second early.
        assertEquals(95_000L, BestPart.snap(96_000, listOf(10_000, 200_000)))
    }

    fun theCurveIsTrustedBeforeTheWordsAndTheWordsBeforeTheFallback() {
        val heat = decaying(40, 50)
        assertEquals(BestPartStart.Source.HEATMAP, BestPart.pick(heat, lyrics, 240_000).source)
        assertEquals(BestPartStart.Source.LYRICS, BestPart.pick(null, lyrics, 240_000).source)
        assertEquals(
            BestPartStart.Source.LYRICS,
            BestPart.pick(Heatmap(segment, List(100) { 0.4f }), lyrics, 240_000).source,
        )
        val nothing = BestPart.pick(null, emptyList(), 200_000)
        assertEquals(BestPartStart.Source.FALLBACK, nothing.source)
        assertEquals(60_000L, nothing.startMs)
    }

    fun theFallbackIsPastTheIntroAndBeforeTheEnd() {
        assertEquals(45_000L, BestPart.fallbackMs(0))
        assertEquals(0L, BestPart.fallbackMs(40_000))
        // A minute-long song: 30% would be inside the intro, so it's held at 20 s.
        assertEquals(20_000L, BestPart.fallbackMs(61_000))
        // A long one: 30% in, still well clear of the last half minute.
        assertEquals(90_000L, BestPart.fallbackMs(300_000))
    }
}

private fun assertTrue(message: String, value: Boolean) = check(value) { message }
private fun assertNotNull(value: Any?) = check(value != null) { "Expected value" }
private fun assertNull(value: Any?) = check(value == null) { "Expected null, got $value" }
private fun assertEquals(expected: Any?, actual: Any?) = check(expected == actual) {
    "Expected $expected, got $actual"
}
fun main() {
    val tests = ReplayBestPartTest()
    tests.theHeatMarkersAreReadOutOfTheNextAnswer()
    tests.anAnswerWithoutHeatMarkersHasNoCurve()
    tests.aVideoWithTooFewMarkersHasNoCurve()
    tests.theChorusBumpWinsOverTheHotOpening()
    tests.aFlatCurveHasNoBestPart()
    tests.aShortSongHasNoBestPart()
    tests.aBumpInTheLastHalfMinuteDoesNotCount()
    tests.theChorusIsWhereTheMostRepeatedLinesFirstCome()
    tests.wordsThatNeverRepeatHaveNoChorus()
    tests.theStartIsPulledBackToALineBeginning()
    tests.theCurveIsTrustedBeforeTheWordsAndTheWordsBeforeTheFallback()
    tests.theFallbackIsPastTheIntroAndBeforeTheEnd()
    println("12 BitChord source tests passed")
    val chorus = listOf(BestPartLyric(28_000L, "Going home"), BestPartLyric(31_000L, "Coming back"),
        BestPartLyric(76_000L, "Going home"), BestPartLyric(79_000L, "Coming back"))
    val peak = Heatmap(2_000, List(100) { i -> (0.60f - 0.002f * i) + if (i in 38..49) 0.24f else 0f })
    check(playerBestPart(peak, chorus, 200_000L)?.source == BestPartStart.Source.HEATMAP)
    check(playerBestPart(peak, chorus, 185_000L)?.source == BestPartStart.Source.HEATMAP)
    check(playerBestPart(peak, emptyList(), 185_000L) == null)
    check(playerBestPart(null, emptyList(), 200_000L) == null)
    check(playerBestPart(null, chorus, 54_000L) == null)
    check(playerBestPart(null, chorus, 200_000L)?.startMs == 27_750L)
    check(playerBestPart(Heatmap(2_000, List(100) { Float.NaN }), chorus, 200_000L)?.source ==
        BestPartStart.Source.LYRICS)
    check(playerBestPart(Heatmap(2_000, List(100) { 0.4f }), emptyList(), 200_000L) == null)
    println("8 Melodify adapter checks passed")
}
