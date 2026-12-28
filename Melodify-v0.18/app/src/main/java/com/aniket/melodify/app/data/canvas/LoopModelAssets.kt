package com.aniket.melodify.app.data.canvas

import android.content.Context
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

// Artwork and loop analysis can overlap during playback. Avoid full model copies on the Java heap.
internal fun mapLoopModel(context: Context, name: String): ByteBuffer =
    context.assets.openFd("loop-models/$name").use { asset ->
        java.io.FileInputStream(asset.fileDescriptor).use { stream ->
            stream.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
        }
    }
