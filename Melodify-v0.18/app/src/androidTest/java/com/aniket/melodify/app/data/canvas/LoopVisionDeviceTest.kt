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
    @Test fun remoteDirectorRunsModelsAndExportsSilentMontage() = kotlinx.coroutines.runBlocking {
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext
        val file = java.io.File.createTempFile("director-test-", ".mp4",app.cacheDir)
        try {
            inst.context.assets.open("director-sequence.mp4").use { input -> file.outputStream().use { input.copyTo(it) } }
            val source = DirectorSource(file,0L,0L,6000L,.9f)
            val ordered = checkNotNull(LoopEditWorker.runEdit(app,listOf(source,source.copy(start=12000)),6000L))
            check(ordered.size==2 && ordered.sumOf { it.length }==6000L)
            val parts = listOf(source.copy(offset=3000,length=2000),source.copy(offset=0,length=2000))
            val result = requireNotNull(BestPartClipStore(app).prepareAuthorized("director-fixture",android.net.Uri.fromFile(file),
                0L,4000L,edit=parts))
            val reader = android.media.MediaMetadataRetriever()
            try {
                check(requireNotNull(result.path).contains("-merged2-"))
                reader.setDataSource(requireNotNull(result.path))
                check(reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() in 3800L..4200L)
                check(reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)!="yes")
                for (t in listOf(200000L,2200000L)) {
                    val bitmap = requireNotNull(reader.getFrameAtTime(t,android.media.MediaMetadataRetriever.OPTION_CLOSEST))
                    check(bitmap.width==320 && bitmap.height==180)
                    val color = bitmap.getPixel(32,32)
                    check(if (t<2000000) Color.red(color)>Color.blue(color)+100 else Color.blue(color)>Color.red(color)+100)
                    bitmap.recycle()
                }
            } finally { reader.release() }
            val store = BestPartClipStore(app)
            val original = java.io.File(requireNotNull(result.path))
            val shots = List(6) { EditShot(if (it%2==0) 2000L else 0L,1300L) }
            val preview = requireNotNull(store.previewStudio(original,shots))
            val saved = store.publishStudio(original,preview,shots)
            check(saved.name.contains("-merged6-"))
            check(store.cached("director-fixture")?.path == saved.path)
            val verify = android.media.MediaMetadataRetriever()
            try {
                verify.setDataSource(saved.path)
                shots.indices.forEach { index ->
                    val frame = requireNotNull(verify.getFrameAtTime((index*1300L+500L)*1000,android.media.MediaMetadataRetriever.OPTION_CLOSEST))
                    val c = frame.getPixel(32,32)
                    check(if (index%2==0) Color.blue(c)>Color.red(c)+100 else Color.red(c)>Color.blue(c)+100)
                    frame.recycle()
                }
            } finally { verify.release() }
            Unit
        } finally { file.delete() }
    }
    @Test fun playbackModelsAreMappedDirectlyFromApk() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (name in listOf("depth-small", "osnet", "mobileclip2-s0-vision-fp16", "nanodet-plus-int8", "yolo11s-pose", "transnetv2", "rtmpose", "posec3d")) {
            val buffer = mapLoopModel(context, "$name.onnx")
            assertTrue(name, buffer.isDirect && buffer.isReadOnly && buffer.remaining() > 0)
        }
    }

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
    @Test fun selfieModelSeparatesRealFaceAndGarmentAndRecipeSurvivesReopen() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val original = instrumentation.context.assets.open("loop-person-fixture.png").use {
            checkNotNull(BitmapFactory.decodeStream(it))
        }
        val cover = CoverRegions.thumbnail(original, CoverDepth.N)
        val root = java.io.File(context.cacheDir, "recipe-test-" + java.util.UUID.randomUUID())
        try {
            val labels = CoverRegions.segment(context, cover)
            assertTrue("Real face segmentation is required", labels.count { it.toInt() == 3 } > 50)
            assertTrue("Real clothing segmentation is required", labels.count { it.toInt() == 4 } > 100)
            assertTrue("Background segmentation is required", labels.count { it.toInt() == 0 } > 100)
            val recipe = kotlinx.coroutines.runBlocking { CoverDepth.recipe(context, original) }
            assertTrue(recipe.focus.x in .25f.. .75f)
            val key = CoverRegions.fingerprint(cover, cover.width, cover.height)
            CoverRecipeStore(root).write(key, recipe)
            val reopened = requireNotNull(CoverRecipeStore(root).read(key))
            assertTrue(recipe.mask.sameAs(reopened.mask))
            assertTrue(recipe.focus == reopened.focus)
            assertTrue(CoverRecipeStore(root).read("a".repeat(64)) == null)
            CoverRecipeStore(root, 1L).write(key, recipe)
            assertTrue(CoverRecipeStore(root).read(key) == null)
        } finally { root.deleteRecursively(); cover.recycle(); original.recycle() }
    }

    @Test fun typographyAndSkinAreLockedWhileHairClothAndWaterHaveSeparateMotion() {
        val n = 100
        val p = IntArray(n*n) { i -> if (i/n % 8 < 4) Color.rgb(50,120,200) else Color.rgb(65,145,220) }
        val labels = ByteArray(n*n) { i ->
            val x = i%n
            val y = i/n
            if (x in 12..47 && y in 10..38) 1 else if (x in 12..47 && y in 39..53) 3
            else if (x in 12..47 && y in 54..90) 4 else 0
        }
        val depths = FloatArray(n*n) { if (labels[it].toInt() == 0) 1f else 3f }
        val atlas = CoverRegions.direct(p, depths, labels, listOf(LoopSubject(LoopRegion(.12f,.10f,.48f,.91f),
            .9f, LoopRegion(.19f,.40f,.40f,.53f))), listOf(LoopRegion(.56f,.55f,.94f,.66f)), n)
        fun pixel(x: Int, y: Int) = atlas[y*n+x]
        assertTrue(Color.green(pixel(30,24)) == CoverRegions.HAIR && Color.red(pixel(30,24)) > 100)
        assertTrue(Color.green(pixel(30,75)) == CoverRegions.CLOTH && Color.red(pixel(30,75)) > 80)
        assertTrue(Color.red(pixel(30,46)) == 0)
        assertTrue(Color.red(pixel(72,60)) == 0)
        assertTrue(Color.red(pixel(1,1)) == 0)
        assertTrue(atlas.any { Color.green(it) == CoverRegions.WATER || Color.green(it) == CoverRegions.ATMOSPHERE })
    }

    @Test fun depthContoursSteerTheMotionMap() {
        val n = 64
        val pixels = IntArray(n*n) { Color.rgb(120,160,220) }
        fun map(sign: Float) = CoverRegions.direct(pixels,FloatArray(n*n) { 100f + sign*(it%n) },
            ByteArray(n*n),emptyList(),emptyList(),n)[32*n+32]
        val rising = map(1f)
        val falling = map(-1f)
        assertTrue(Color.green(rising)==CoverRegions.ATMOSPHERE && Color.green(falling)==CoverRegions.ATMOSPHERE)
        assertTrue(Color.blue(rising)<100 && Color.blue(falling)>155)
    }

    @Test fun realOcrProtectsTitleOnGeneratedCover() {
        val cover = Bitmap.createBitmap(504,504,Bitmap.Config.ARGB_8888)
        try {
            Canvas(cover).apply {
                drawColor(Color.WHITE)
                drawText("MOONLIGHT", 28f, 210f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.BLACK
                    textSize = 64f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                })
            }
            val boxes = CoverRegions.textRegions(cover)
            assertTrue("Actual OCR must recognize the title region", boxes.any { it.top < .42f && it.bottom > .30f && it.width > .25f })
        } finally { cover.recycle() }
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
