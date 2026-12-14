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
    private val library: dagger.Lazy<AudiobookLibrary>,
) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        active?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val book = dataSpec.uri.scheme == AUDIOBOOK_SCHEME
        val source = (if (book) books else standard).createDataSource()
        active = source
        listeners.forEach(source::addTransferListener)
        val request = if (book) {
            val resolved = try {
                runBlocking(Dispatchers.IO) { library.get().resolve(dataSpec.uri) }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("Audiobook preparation was interrupted.")
            }
            dataSpec.withUri(resolved)
        } else dataSpec
        return source.open(request)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        checkNotNull(active).read(buffer, offset, length)

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders.orEmpty()

    override fun close() {
        val source = active
        active = null
        source?.close()
    }
}
