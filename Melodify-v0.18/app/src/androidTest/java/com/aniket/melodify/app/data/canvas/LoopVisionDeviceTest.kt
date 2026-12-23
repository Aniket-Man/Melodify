package com.aniket.melodify.app.data.canvas

import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LoopVisionDeviceTest {
    @Test fun packagedModelsActuallyRunOnDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap = Bitmap.createBitmap(320, 192, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bitmap).apply {
                drawColor(Color.DKGRAY)
                val paint = Paint().apply { color = Color.CYAN }
                drawRect(32f, 30f, 148f, 170f, paint)
                paint.color = Color.YELLOW
                drawCircle(210f, 78f, 38f, paint)
            }
            // Strictly instantiate the packaged models; no catch-and-classic fallback in this test.
            LocalLoopVision.open(context, usePose = true, allowLegacyFallback = false).use { vision ->
                val detections = vision.detect(bitmap)
                assertTrue(detections.all { it.region.valid() && it.confidence.isFinite() })
                // Force actual pose inference even when the generated pattern has no people.
                val pose = vision.estimatePose(bitmap, LoopRegion(.1f, .1f, .9f, .9f))
                assertTrue(pose == null || pose.valid())
                assertFalse(bitmap.isRecycled)
                // A second inference exercises model reuse and frame ownership.
                assertTrue(vision.detect(bitmap).all { it.region.valid() })
            }
        } finally { bitmap.recycle() }
    }
    @Test fun nanoDetFindsRealPersonAndLegacyComparatorStillRuns() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        val bitmap=instrumentation.context.assets.open("loop-person-fixture.png").use { checkNotNull(BitmapFactory.decodeStream(it)) }
        try {
            LoopMaskTracker(context).use { masks ->
                val seed = LoopRegion(.05f,.04f,.78f,.98f)
                assertTrue("EdgeTAM must return a valid subject", masks.infer(bitmap, 1L, seed)?.valid() == true)
                assertTrue("EdgeTAM must propagate", masks.infer(bitmap, 250L, null)?.valid() == true)
            }
            val focus = CoverDepth.analyze(context, bitmap)
            assertTrue(focus.x in .25f.. .75f && focus.y in .25f.. .75f)
            LoopAppearance(context).use { appearance ->
                val descriptor = appearance.encode(bitmap, listOf(LoopSubject(LoopRegion(), 1f))).single()
                assertTrue(descriptor.size == 512 && descriptor.all { it.isFinite() })
            }
            YoloPoseLoopPerson.open(context).use { model ->
                assertTrue("YOLO must detect the real fixture", model.detect(bitmap).any {
                    it.region.valid() && it.confidence >= .25f
                })
            }
            NanoDetLoopPerson.open(context).use { model ->
                val people=model.detect(bitmap)
                assertTrue("NanoDet must find the astronaut, not just run",people.any { it.region.valid() && it.confidence >= .25f })
                assertTrue(people==model.detect(bitmap))
            }
            LocalLoopVision.open(context,usePose=false,legacyPersonDetector=true,allowLegacyFallback=false).use { old ->
                assertTrue(old.detect(bitmap).any { it.region.valid() })
            }
        } finally { bitmap.recycle() }
    }
    @Test fun mobileClipImageOnlyUnderstandsRealAstronaut() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val bitmap=instrumentation.context.assets.open("loop-person-fixture.png").use { checkNotNull(BitmapFactory.decodeStream(it)) }
        try {
            val frame=MobileClipFrame.capture(bitmap)
            MobileClipLoopScorer.open(instrumentation.targetContext).use { scorer ->
                val scores=scorer.similarities(frame)
                assertTrue(scores.size==8 && scores.values.all(Float::isFinite))
                assertTrue("astronaut should match person prompt over cat",scores.getValue("test_person")>scores.getValue("test_cat"))
                assertTrue(scorer.score(frame) in -1f..1f)
            }
        } finally { bitmap.recycle() }
    }
}
