package com.aniket.melodify.app.data.audiobook

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.room.Room
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

@Singleton
class AudiobookLibrary @Inject constructor(@ApplicationContext private val context: Context) {
    private val files = File(context.noBackupFilesDir, "audiobooks").apply { mkdirs() }
    private val cache = File(context.cacheDir, "audiobook-pages").apply { mkdirs() }
    private val database = Room.databaseBuilder(context, AudiobookDatabase::class.java, File(files, "library.db").path).build()
    private val dao = database.books()
    private val json = Json { ignoreUnknownKeys = true }
    private val pdf = PdfBooks(context)
    private val readerPrefs = context.getSharedPreferences("melodify_audiobooks", Context.MODE_PRIVATE)
    private val _readerSettings = MutableStateFlow(BookReaderSettings(
        readerPrefs.getString("language", "").orEmpty(), readerPrefs.getString("voice", null),
        readerPrefs.getFloat("speed", 1f), readerPrefs.getBoolean("follow", true),
        readerPrefs.getBoolean("original_page", false),
    ))
    val readerSettings = _readerSettings.asStateFlow()

    internal fun updateReaderSettings(settings: BookReaderSettings) {
        _readerSettings.value = settings
        readerPrefs.edit().putString("language", settings.language).putString("voice", settings.voice)
            .putFloat("speed", settings.speed).putBoolean("follow", settings.follow)
            .putBoolean("original_page", settings.originalPage).apply()
    }

    internal fun followOverride(bookId: String): Boolean? = "follow/$bookId".let { key ->
        readerPrefs.getBoolean(key, true).takeIf { readerPrefs.contains(key) }
    }

    internal fun setFollowOverride(bookId: String, follow: Boolean) {
        readerPrefs.edit().putBoolean("follow/$bookId", follow).apply()
    }

    internal suspend fun originalPage(book: Audiobook, index: Int, text: List<String>): PdfReadPage =
        withContext(Dispatchers.IO) { pdf.readAlongPage(book, index, text) }

    internal suspend fun diskUsage(): Pair<Long, Long> = withContext(Dispatchers.IO) {
        cache.walkTopDown().filter(File::isFile).sumOf(File::length) to
            File(files, "offline").walkTopDown().filter(File::isFile).sumOf(File::length)
    }
    private val narration = BookNarration(context)
    private val prepareLock = Mutex()
    private val catalogLock = Mutex()
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            val url = chain.request().url
            if (!url.isHttps || url.host != "librivox.org" && !LibriVox.isArchiveHost(url.host)) {
                throw IOException("The audiobook source redirected outside the approved catalog.")
            }
            chain.proceed(chain.request())
        }
        .build()

    val books = dao.observeBooks().map { records -> records.mapNotNull(::decode) }
    val progress = dao.observeProgress()
    fun bookmarks(book: String) = dao.observeBookmarks(book)
    suspend fun progressFor(book: String) = dao.progress(book)
    suspend fun book(id: String): Audiobook? = dao.book(id)?.let(::decode)

    suspend fun saveProgress(progress: BookProgress) {
        database.withTransaction {
            if (dao.book(progress.bookId) != null) dao.saveProgress(progress)
        }
    }

    suspend fun addBookmark(bookmark: BookBookmark) = dao.saveBookmark(bookmark)
    suspend fun removeBookmark(id: String) = dao.removeBookmark(id)

    suspend fun inspect(uri: Uri): Pair<Audiobook, String> = withContext(Dispatchers.IO) {
        if (uri.scheme != "content") throw BookException("Choose a PDF with the system file picker.")
        pdf.inspect(uri)
    }

    suspend fun save(book: Audiobook): Audiobook = withContext(Dispatchers.IO) {
        val saved = if (book.isPdf) {
            val uri = Uri.parse(book.document)
            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                throw BookException("This provider didn’t grant lasting access. Choose a PDF from device storage.")
            }
            book
        } else book
        val covered = if (saved.cover == null) saved.copy(cover = placeholder(saved)) else saved
        dao.saveBook(BookRecord(covered.id, json.encodeToString(covered), covered.isPdf, System.currentTimeMillis()))
        covered
    }

    suspend fun relink(old: Audiobook, uri: Uri): Audiobook = withContext(Dispatchers.IO) {
        if (uri.scheme != "content") throw BookException("Choose a PDF with the system file picker.")
        val replacement = pdf.inspect(uri, old.id).first
        if (old.fingerprint != replacement.fingerprint) throw BookException("Choose the original PDF to keep this book’s progress.")
        save(old.copy(document = replacement.document)).also {
            if (old.document != it.document) releaseGrant(old.document)
        }
    }

    internal suspend fun installOcr(language: String) = withContext(Dispatchers.IO) { pdf.installOcr(language) }
    internal suspend fun hasScanPack(language: String): Boolean = withContext(Dispatchers.IO) { pdf.hasOcr(language) }
    internal suspend fun removeScanPack(language: String) = withContext(Dispatchers.IO) { pdf.removeOcr(language) }

    internal suspend fun scanPreview(book: Audiobook): String = withContext(Dispatchers.IO) {
        pdf.page(book, book.firstReadablePage).joinToString("\n\n").take(700)
    }

    internal suspend fun coverChoices(book: Audiobook): List<CoverChoice> =
        withContext(Dispatchers.IO) { BookCoverLookup.choices(book) }

    internal suspend fun setOnlineCover(book: Audiobook, choice: CoverChoice): Audiobook = withContext(Dispatchers.IO) {
        if (!choice.url.isHttps || choice.url.host != "covers.openlibrary.org") throw BookException("Invalid cover source.")
        val bytes = bookLookupHttp.newCall(Request.Builder().url(choice.url).build()).awaitBookResponse().use {
            if (!it.isSuccessful || !it.header("Content-Type").orEmpty().startsWith("image/")) {
                throw BookException("That cover is unavailable. Choose another cover.")
            }
            val body = it.body ?: throw BookException("That cover is unavailable.")
            body.byteStream().readBounded(2 * 1024 * 1024)
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..4096 || bounds.outHeight !in 1..4096) throw BookException("That cover couldn’t be read.")
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 960) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw BookException("That cover couldn’t be read.")
        try {
            book.copy(cover = pdf.saveCover(bitmap, "${book.id}-user-${java.util.UUID.randomUUID()}"))
        } finally {
            bitmap.recycle()
        }
    }

    suspend fun setCover(book: Audiobook, uri: Uri): Audiobook = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw BookException("Choose a readable image.")
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 960) sample *= 2
        val bitmap = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw BookException("The cover image couldn’t be read.")
        try {
            book.copy(cover = pdf.saveCover(bitmap, "${book.id}-user-${java.util.UUID.randomUUID()}"))
        } finally {
            bitmap.recycle()
        }
    }

    suspend fun remove(book: Audiobook) = withContext(Dispatchers.IO) {
        prepareLock.withLock {
            database.withTransaction {
                dao.removeBookmarks(book.id)
                dao.removeProgress(book.id)
                dao.removeBook(book.id)
            }
            File(files, "covers/${book.id}.jpg").delete()
            File(files, "covers/${book.id}-placeholder.jpg").delete()
            File(files, "covers").listFiles()?.filter { it.name.startsWith("${book.id}-user-") }?.forEach(File::delete)
            File(files, "offline/${book.id}").deleteRecursively()
            File(cache, book.id).deleteRecursively()
            readerPrefs.edit().remove("follow/${book.id}").apply()
        }
        releaseGrant(book.document)
    }

    private suspend fun releaseGrant(document: String?) {
        if (document == null || booksSnapshot().any { it.document == document }) return
        runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(document), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    private suspend fun booksSnapshot(): List<Audiobook> = books.first()

    suspend fun refreshCatalog(force: Boolean): Int = withContext(Dispatchers.IO) {
        catalogLock.withLock {
            var successes = 0
            for (id in LibriVox.ids) {
                currentCoroutineContext().ensureActive()
                val existing = dao.book("lv-$id")
                if (!force && existing != null && System.currentTimeMillis() - existing.refreshedAt < TimeUnit.DAYS.toMillis(7)) {
                    successes++
                    continue
                }
                try {
                    val request = Request.Builder().url(LibriVox.endpoint(id)).build()
                    val fresh = http.newCall(request).awaitBookResponse().use { response ->
                        if (!response.isSuccessful || response.request.url.host != "librivox.org") throw BookException("LibriVox couldn’t load.")
                        val body = response.body ?: throw BookException("LibriVox couldn’t load.")
                        val payload = body.byteStream().readNBytesCompat(1_500_000)
                        LibriVox.parse(id, payload.toString(Charsets.UTF_8))
                    }
                    val previous = existing?.let(::decode)
                    save(previous?.let { fresh.copy(title = it.title, author = it.author, cover = it.cover) } ?: fresh)
                    successes++
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Cached editions stay available even when the catalog is down.
                }
                kotlinx.coroutines.delay(300)
            }
            successes
        }
    }

    suspend fun voices(language: String) = narration.voices(language)
    internal suspend fun modelsReady(source: String, target: String) = narration.modelsReady(source, target)
    suspend fun installModels(source: String, target: String, wifiOnly: Boolean) = narration.installModels(source, target, wifiOnly)

    suspend fun previewVoice(language: String, voice: String?): File = withContext(Dispatchers.IO) {
        val text = when (language.substringBefore('-')) {
            "hi" -> "मेलोडिफ़ाई में अपनी किताब सुनिए।"
            "bn" -> "মেলোডিফাইতে আপনার বই শুনুন।"
            "en" -> "Listen to your book in Melodify."
            else -> "1, 2, 3, 4, 5."
        }
        val file = File(cache, "voice-preview.wav")
        narration.synthesize(listOf(text), language, voice, file)
        file
    }

    fun downloaded(book: Audiobook, index: Int, language: String = book.language, voice: String? = book.voice): Boolean =
        if (book.isPdf) pageReady(pdfFile(book, index, language, voice, pinned = true))
        else downloadFile(book, index).let { it.isFile && it.length() > 0 }

    fun variant(language: String, voice: String?): String = "$language/${voice.orEmpty()}"

    internal fun preparedPage(book: Audiobook, index: Int, language: String, voice: String?): PreparedPage? {
        val pinned = pdfFile(book, index, language, voice, pinned = true)
        val cached = pdfFile(book, index, language, voice, pinned = false)
        val path = if (pageReady(pinned)) pinned else cached
        return runCatching { json.decodeFromString<PreparedPage>(pageMeta(path).readText()) }.getOrNull()
    }

    suspend fun preparePage(book: Audiobook, index: Int, language: String, voice: String?, pinned: Boolean = false): File =
        withContext(Dispatchers.IO) {
            prepareLock.withLock {
                val offline = pdfFile(book, index, language, voice, pinned = true)
                val temporary = pdfFile(book, index, language, voice, pinned = false)
                if (pageReady(offline)) return@withLock offline
                if (!pinned && pageReady(temporary)) {
                    temporary.setLastModified(System.currentTimeMillis())
                    return@withLock temporary
                }
                val output = if (pinned) offline else temporary
                val parent = requireNotNull(output.parentFile).apply { mkdirs() }
                if (parent.usableSpace < 80L * 1024 * 1024) throw BookException("Free up storage before preparing narration.")
                val staged = File.createTempFile("page-", ".wav", parent)
                val stagedMeta = File.createTempFile("page-", ".json", parent)
                try {
                    if (pageReady(temporary)) {
                        temporary.copyTo(staged, overwrite = true)
                        pageMeta(temporary).copyTo(stagedMeta, overwrite = true)
                    } else {
                        val source = pdf.page(book, index)
                        currentCoroutineContext().ensureActive()
                        val paragraphs = translated(book, index, source, language)
                        val offsets = narration.synthesize(paragraphs, language, voice, staged)
                        stagedMeta.writeText(json.encodeToString(PreparedPage(source, offsets, paragraphs)))
                    }
                    currentCoroutineContext().ensureActive()
                    if (!staged.renameTo(output) || !stagedMeta.renameTo(pageMeta(output))) {
                        throw BookException("The prepared page couldn’t be saved.")
                    }
                    if (!pinned) trimCache(output)
                    output
                } finally {
                    staged.delete()
                    stagedMeta.delete()
                }
            }
        }

    private suspend fun translated(book: Audiobook, index: Int, source: List<String>, language: String): List<String> {
        if (book.language == language) return source
        val dir = File(cache, "${book.id}/translations").apply { mkdirs() }
        val file = File(dir, "${cacheKey(book, language, null)}-$index.json")
        runCatching { json.decodeFromString<List<String>>(file.readText()) }.getOrNull()?.let { return it }
        return narration.translate(source, book.language, language).also { output ->
            val temp = File.createTempFile("translation-", ".json", dir)
            try {
                temp.writeText(json.encodeToString(output))
                temp.renameTo(file)
            } finally {
                temp.delete()
            }
        }
    }

    suspend fun resolve(uri: Uri): Uri {
        val id = uri.authority ?: throw BookException("The audiobook is unavailable.")
        val index = uri.pathSegments.firstOrNull()?.toIntOrNull() ?: throw BookException("The chapter is unavailable.")
        val book = book(id) ?: throw BookException("The audiobook was removed.")
        if (index !in 0 until book.sectionCount) throw BookException("The chapter is unavailable.")
        return if (book.isPdf) {
            val language = uri.getQueryParameter("lang") ?: throw BookException("Choose a narration language.")
            Uri.fromFile(preparePage(book, index, language, uri.getQueryParameter("voice")))
        } else {
            val local = downloadFile(book, index)
            if (downloaded(book, index)) Uri.fromFile(local)
            else {
                val audio = book.sections[index].audio
                if (!LibriVox.approvedAudio(book.id, audio)) throw BookException("This recording is unavailable.")
                Uri.parse(audio)
            }
        }
    }

    suspend fun download(book: Audiobook, index: Int, update: (Long, Long?) -> Unit) = withContext(Dispatchers.IO) {
        val file = downloadFile(book, index)
        if (downloaded(book, index)) return@withContext
        val audio = book.sections[index].audio
        if (!LibriVox.approvedAudio(book.id, audio)) throw BookException("This recording is unavailable.")
        val parent = requireNotNull(file.parentFile).apply { mkdirs() }
        val temp = File.createTempFile("chapter-", ".part", parent)
        try {
            http.newCall(Request.Builder().url(audio).build()).awaitBookResponse().use { response ->
                val url = response.request.url
                if (!response.isSuccessful || !url.isHttps ||
                    !(url.host == "archive.org" || url.host.endsWith(".archive.org"))
                ) throw BookException("The chapter couldn’t download. Check your connection and retry.")
                val body = response.body ?: throw BookException("The chapter audio is missing.")
                val total = body.contentLength().takeIf { it >= 0 }
                if ((total ?: 0) > MAX_CHAPTER_BYTES || parent.usableSpace < (total ?: 8_000_000L) + 8_000_000L) {
                    throw BookException("Free up storage before downloading this chapter.")
                }
                var count = 0L
                var report = 0L
                temp.outputStream().buffered().use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(48 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            count += n
                            if (count > MAX_CHAPTER_BYTES) throw BookException("This audio file exceeds the download limit.")
                            out.write(buffer, 0, n)
                            if (count - report >= 128 * 1024) {
                                report = count
                                update(count, total)
                            }
                        }
                    }
                }
                if (count == 0L || total != null && total != count || !isAudio(temp)) {
                    throw BookException("The chapter download was incomplete or unreadable. Retry to download it again.")
                }
                currentCoroutineContext().ensureActive()
                if (!temp.renameTo(file)) throw BookException("The chapter couldn’t be saved.")
                update(count, total)
            }
        } finally {
            temp.delete()
        }
    }

    suspend fun removeOffline(book: Audiobook) = withContext(Dispatchers.IO) {
        prepareLock.withLock { File(files, "offline/${book.id}").deleteRecursively() }
    }

    private fun isAudio(file: File): Boolean {
        val extractor = android.media.MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            (0 until extractor.trackCount).any { extractor.getTrackFormat(it).getString("mime")?.startsWith("audio/") == true }
        } catch (_: IOException) {
            false
        } finally {
            extractor.release()
        }
    }

    private fun trimCache(keep: File) {
        val all = cache.walkTopDown().filter { it.isFile && it.extension == "wav" }.toList()
        var bytes = all.sumOf(File::length)
        for (candidate in all.sortedBy(File::lastModified)) {
            if (bytes <= 192L * 1024 * 1024) break
            if (candidate == keep) continue
            val length = candidate.length()
            if (candidate.delete()) {
                pageMeta(candidate).delete()
                bytes -= length
            }
        }
        val translations = cache.walkTopDown().filter { it.isFile && it.parentFile?.name == "translations" }.toList()
        var textBytes = translations.sumOf(File::length)
        for (file in translations.sortedBy(File::lastModified)) {
            if (textBytes <= 12L * 1024 * 1024) break
            val length = file.length()
            if (file.delete()) textBytes -= length
        }
    }

    private fun placeholder(book: Audiobook): String {
        val file = File(files, "covers/${book.id}-placeholder.jpg")
        if (file.isFile) return Uri.fromFile(file).toString()
        val bitmap = Bitmap.createBitmap(360, 510, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val hue = Math.floorMod(book.id.hashCode(), 360).toFloat()
            canvas.drawColor(Color.HSVToColor(floatArrayOf(hue, .48f, .29f)))
            val paint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                typeface = Typeface.create("serif", Typeface.BOLD)
                textSize = 36f
            }
            canvas.save()
            canvas.translate(29f, 64f)
            StaticLayout.Builder.obtain(book.title, 0, book.title.length, paint, 302)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(7).setEllipsize(android.text.TextUtils.TruncateAt.END)
                .build().draw(canvas)
            canvas.restore()
            paint.textSize = 21f
            paint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            val author = android.text.TextUtils.ellipsize(book.author, paint, 302f, android.text.TextUtils.TruncateAt.END)
            canvas.drawText(author.toString(), 29f, 450f, paint)
            return pdf.saveCover(bitmap, "${book.id}-placeholder")
        } finally {
            bitmap.recycle()
        }
    }

    private fun decode(record: BookRecord): Audiobook? =
        runCatching { json.decodeFromString<Audiobook>(record.json) }.getOrNull()

    private fun downloadFile(book: Audiobook, index: Int) =
        File(files, "offline/${book.id}/${book.sections[index].id}.mp3")

    private fun pdfFile(book: Audiobook, index: Int, language: String, voice: String?, pinned: Boolean): File {
        val root = if (pinned) File(files, "offline") else cache
        return File(root, "${book.id}/${cacheKey(book, language, voice)}-$index.wav")
    }

    private fun cacheKey(book: Audiobook, language: String, voice: String?): String {
        val input = "1|${book.fingerprint}|${book.language}|$language|${voice.orEmpty()}"
        return MessageDigest.getInstance("SHA-256").digest(input.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
    }

    private fun pageMeta(file: File) = File(file.parentFile, file.nameWithoutExtension + ".json")
    private fun pageReady(file: File) = file.isFile && file.length() > 44 && pageMeta(file).isFile

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val read = read(buffer)
            if (read < 0) return out.toByteArray()
            if (out.size() + read > limit) throw BookException("LibriVox returned too much metadata.")
            out.write(buffer, 0, read)
        }
    }

    private companion object { const val MAX_CHAPTER_BYTES = 180L * 1024 * 1024 }
}
