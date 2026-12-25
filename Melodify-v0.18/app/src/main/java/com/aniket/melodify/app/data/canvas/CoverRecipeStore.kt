package com.aniket.melodify.app.data.canvas

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/** Persist compact lossless mask only, never a cover or rendered video. */
internal class CoverRecipeStore(root: File, private val budget: Long = 16L*1024*1024) {
    private val dir = File(root, "cover-motion-v2")
    private fun file(key: String): File {
        require(key.matches(Regex("[0-9a-f]{64}")))
        return File(dir, "$key.recipe")
    }

    fun read(key: String): CoverRecipe? {
        val path = file(key)
        if (!path.isFile) return null
        return try {
            val recipe = DataInputStream(AtomicFile(path).openRead()).use { input ->
                check(input.readInt() == 2)
                val x = input.readFloat()
                val y = input.readFloat()
                check(x in .25f.. .75f && y in .25f.. .75f)
                check(path.length() in 12L..300_000L)
                val bytes = input.readBytes()
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                check(options.outWidth == CoverDepth.N && options.outHeight == CoverDepth.N)
                val mask = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                    BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }))
                CoverRecipe(LoopFocus(x,y), mask)
            }
            path.setLastModified(System.currentTimeMillis())
            recipe
        } catch (e: Exception) {
            AtomicFile(path).delete()
            null
        }
    }

    fun write(key: String, recipe: CoverRecipe) {
        if (!dir.isDirectory && !dir.mkdirs()) return
        val atomic = AtomicFile(file(key))
        try {
            val stream = atomic.startWrite()
            try {
                val out = DataOutputStream(stream)
                out.writeInt(2)
                out.writeFloat(recipe.focus.x)
                out.writeFloat(recipe.focus.y)
                check(recipe.mask.compress(Bitmap.CompressFormat.PNG, 100, out))
                out.flush()
                atomic.finishWrite(stream)
            } catch (e: Exception) {
                atomic.failWrite(stream)
                throw e
            }
            val files = dir.listFiles { it -> it.name.endsWith(".recipe") }.orEmpty().sortedBy { it.lastModified() }
            var bytes = files.sumOf { it.length() }
            for (entry in files) {
                if (bytes <= budget) break
                val length = entry.length()
                if (entry.delete()) bytes -= length
            }
        } catch (e: Exception) {
            android.util.Log.w("CoverDepth", "Could not persist motion mask", e)
        }
    }
}
