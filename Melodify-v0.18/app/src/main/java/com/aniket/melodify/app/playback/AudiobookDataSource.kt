package com.aniket.melodify.app.playback

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.aniket.melodify.app.data.audiobook.AudiobookLibrary
import java.io.InterruptedIOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

internal const val AUDIOBOOK_SCHEME = "melodify-book"

@UnstableApi
internal class AudiobookDataSource(
    private val standard: DataSource.Factory,
    private val books: DataSource.Factory,
    private val streams: BookStreamCache,
    private val library: dagger.Lazy<AudiobookLibrary>,
) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var retained: java.io.File? = null
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        active?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val book = dataSpec.uri.scheme == AUDIOBOOK_SCHEME
        val resolved = if (book) {
            try {
                runBlocking(Dispatchers.IO) { library.get().resolve(dataSpec.uri) }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("Audiobook preparation was interrupted.")
            }
        } else dataSpec.uri
        val remoteBook = book && resolved.scheme == "https"
        val source = when {
            remoteBook -> streams.source()
            book -> books.createDataSource()
            else -> standard.createDataSource()
        }
        active = source
        listeners.forEach(source::addTransferListener)
        val request = when {
            remoteBook -> streams.request(dataSpec, resolved)
            book -> dataSpec.withUri(resolved)
            else -> dataSpec
        }
        if (book && resolved.scheme == "file") {
            resolved.path?.let { java.io.File(it) }?.also {
                library.get().retainAudio(it)
                retained = it
            }
        }
        return try {
            source.open(request)
        } catch (failure: Exception) {
            runCatching { close() }
            throw failure
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        checkNotNull(active).read(buffer, offset, length)

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders.orEmpty()

    override fun close() {
        val source = active
        active = null
        try {
            source?.close()
        } finally {
            retained?.let { library.get().releaseAudio(it) }
            retained = null
        }
    }
}
