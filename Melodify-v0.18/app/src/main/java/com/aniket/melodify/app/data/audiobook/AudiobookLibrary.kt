package com.aniket.melodify.app.data.audiobook

import android.content.Context
import coil.imageLoader
import coil.request.ImageRequest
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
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
    private val nativePdf by lazy { loadNativePdfEngines(context) }
    private val pdf = PdfBooks(context)
    private val pdfImport = PdfImport(context)
    internal val offlinePlans = BookOfflinePlans(context)
    private val readerPrefs = context.getSharedPreferences("melodify_audiobooks", Context.MODE_PRIVATE)
    private val _readerSettings = MutableStateFlow(BookReaderSettings(
        readerPrefs.getString("language", "").orEmpty(), readerPrefs.getString("voice", null),
        readerPrefs.getFloat("speed", 1f), readerPrefs.getBoolean("follow", true),
        readerPrefs.getBoolean("original_page", false),
        readerPrefs.getBoolean("wifi_only_translation", true),
    ))
    val readerSettings = _readerSettings.asStateFlow()

    internal fun updateReaderSettings(settings: BookReaderSettings) {
        _readerSettings.value = settings
        readerPrefs.edit().putString("language", settings.language).putString("voice", settings.voice)
            .putFloat("speed", settings.speed).putBoolean("follow", settings.follow)
            .putBoolean("original_page", settings.originalPage)
            .putBoolean("wifi_only_translation", settings.wifiOnlyTranslation).apply()
    }

    internal fun setTranslationWifiOnly(required: Boolean) {
        updateReaderSettings(_readerSettings.value.copy(wifiOnlyTranslation = required))
    }

    internal fun followOverride(bookId: String): Boolean? = "follow/$bookId".let { key ->
        readerPrefs.getBoolean(key, true).takeIf { readerPrefs.contains(key) }
    }

    internal fun setFollowOverride(bookId: String, follow: Boolean) {
        readerPrefs.edit().putBoolean("follow/$bookId", follow).apply()
    }

    internal suspend fun originalPage(book: Audiobook, index: Int, text: List<String>): PdfReadPage =
        withContext(Dispatchers.IO) {
            val cached = cachedSource(book, index)?.takeIf { it.text == text }
            val rendered = pdf.readAlongPage(book, index, text, cached?.regions)
            if (cached != null && cached.regions == null && rendered.regions.isNotEmpty()) {
                writeLayer(sourceFile(book, index), json.encodeToString(cached.copy(regions = rendered.regions)))
                trimTextLayers()
            }
            rendered
        }

    internal suspend fun diskUsage(): Pair<Long, Long> = withContext(Dispatchers.IO) {
        val prepared = cache.walkTopDown().filter(File::isFile).sumOf(File::length)
        val streamed = File(context.cacheDir, "audiobook-streams").walkTopDown().filter(File::isFile).sumOf(File::length)
        (prepared + streamed) to
            File(files, "offline").walkTopDown().filter(File::isFile).sumOf(File::length)
    }
    private val narration = BookNarration(context)
    private val prepareLock = Mutex()
    private val passageLock = Mutex()
    private val cacheFiles = Any()
    private val openFiles = mutableMapOf<File, Int>()
    private val removeWhenClosed = mutableSetOf<File>()

    internal fun retainAudio(file: File) = synchronized(cacheFiles) {
        openFiles[file] = (openFiles[file] ?: 0) + 1
    }

    internal fun releaseAudio(file: File) = synchronized(cacheFiles) {
        val count = openFiles[file] ?: return@synchronized
        if (count == 1) {
            openFiles.remove(file)
            if (removeWhenClosed.remove(file)) {
                file.delete()
                pageMeta(file).delete()
            }
        } else openFiles[file] = count - 1
    }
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

    internal suspend fun privateSearch(query: String): List<Audiobook> = withContext(Dispatchers.IO) {
        val normalized = normalizedBookSearch(query)
        dao.importedBooks().mapNotNull(::decode).filter { matchesPrivateBook(it, normalized) }
    }

    suspend fun saveProgress(progress: BookProgress) {
        database.withTransaction {
            if (dao.book(progress.bookId) != null) dao.saveProgress(progress)
        }
    }

    suspend fun addBookmark(bookmark: BookBookmark) = dao.saveBookmark(bookmark)
    suspend fun removeBookmark(id: String) = dao.removeBookmark(id)

    internal suspend fun inspect(uri: Uri, progress: (PdfCopyProgress) -> Unit = {}): Pair<Audiobook, String> =
        withContext(Dispatchers.IO) {
            val input = pdfImport.open(uri, progress)
            try {
                pdf.inspect(input.uri, displayName = input.name, knownFingerprint = input.fingerprint)
            } catch (failure: Exception) {
                withContext(kotlinx.coroutines.NonCancellable) { releaseDocument(input.uri.toString()) }
                throw failure
            }
        }

    suspend fun save(book: Audiobook): Audiobook = withContext(Dispatchers.IO) {
        val uri = book.document?.let(Uri::parse)
        val pending = uri?.let(pdfImport::pendingFile)
        val retained = pending?.let(pdfImport::promote)
        try {
            val saved = when {
                retained != null -> book.copy(document = Uri.fromFile(retained).toString())
                uri == null || pdfImport.retainedFile(uri)?.isFile == true -> book
                uri.scheme == "content" -> {
                    try {
                        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: SecurityException) {
                        throw BookException("The PDF link expired. Pick the file again to save its local copy.")
                    }
                    book
                }
                else -> throw BookException("The local PDF copy is unavailable. Choose Find PDF again.")
            }
            val covered = if (saved.cover == null) saved.copy(cover = placeholder(saved)) else saved
            dao.saveBook(BookRecord(covered.id, json.encodeToString(covered), covered.isPdf, System.currentTimeMillis()))
            covered
        } catch (failure: Exception) {
            if (pending != null && retained != null) {
                withContext(kotlinx.coroutines.NonCancellable) {
                    if (dao.book(book.id)?.let(::decode)?.document != Uri.fromFile(retained).toString()) retained.renameTo(pending)
                }
            }
            throw failure
        }
    }

    internal suspend fun discardImport(book: Audiobook) = withContext(Dispatchers.IO) { releaseDocument(book.document) }

    internal suspend fun relink(old: Audiobook, uri: Uri, progress: (PdfCopyProgress) -> Unit = {}): Audiobook = withContext(Dispatchers.IO) {
        val input = pdfImport.open(uri, progress)
        try {
            val replacement = pdf.inspect(input.uri, old.id, input.name, input.fingerprint).first
            if (old.fingerprint != replacement.fingerprint) throw BookException("Choose the original PDF to keep this book’s progress.")
            save(old.copy(document = replacement.document)).also {
                if (old.document != it.document) releaseDocument(old.document)
            }
        } finally {
            withContext(kotlinx.coroutines.NonCancellable) { releaseDocument(input.uri.toString()) }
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
        releaseDocument(book.document)
    }

    private suspend fun releaseDocument(document: String?) {
        if (document == null || booksSnapshot().any { it.document == document }) return
        val uri = Uri.parse(document)
        val owned = pdfImport.pendingFile(uri) ?: pdfImport.retainedFile(uri)
        if (owned != null) owned.delete()
        else if (uri.scheme == "content") runCatching {
            context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private suspend fun booksSnapshot(): List<Audiobook> = books.first()

    suspend fun seedCatalog() = withContext(Dispatchers.IO) {
        catalogLock.withLock {
            for (id in LibriVox.ids) {
                currentCoroutineContext().ensureActive()
                val previous = dao.book("lv-$id")
                val existing = previous?.let(::decode)
                if (existing?.synopsis != null) continue
                val book = runCatching {
                    val fixture = context.assets.open("librivox/$id.json").bufferedReader().use { it.readText() }
                    LibriVox.parse(id, fixture)
                }.getOrNull() ?: continue
                // Seed metadata never replaces a user's title, author, or cover.
                if (previous != null && existing != null) {
                    if (book.synopsis != null) dao.saveBook(previous.copy(json = json.encodeToString(
                        existing.copy(synopsis = book.synopsis),
                    )))
                } else {
                    // Timestamp zero forces refresh when online. This does not save any audio.
                    dao.saveBook(BookRecord(book.id, json.encodeToString(book), false, 0L))
                }
            }
        }
    }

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
                    save(previous?.let { fresh.copy(title = it.title, author = it.author, cover = it.cover, synopsis = fresh.synopsis ?: it.synopsis) } ?: fresh)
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

    private val publicCatalog by lazy { CatalogSource(File(context.cacheDir, "librivox-catalog"), http) }

    internal suspend fun catalogPage(field: CatalogField, query: String, offset: Int): CatalogPage =
        publicCatalog.page(field, query, offset)

    private fun authorPermissionKey(book: Audiobook) =
        "author-online/${book.id}/${PublicAuthorLookup.key(book.author)}"

    internal fun authorLookupAllowed(book: Audiobook): Boolean =
        !book.isPdf || readerPrefs.getBoolean(authorPermissionKey(book), false)

    internal fun allowAuthorLookup(book: Audiobook) {
        if (book.isPdf && hasAuthorName(book.author)) {
            readerPrefs.edit().putBoolean(authorPermissionKey(book), true).apply()
        }
    }

    internal suspend fun authorEditions(book: Audiobook, fetchOnline: Boolean): List<CatalogEdition> {
        if (!authorLookupAllowed(book) || !hasAuthorName(book.author)) return emptyList()
        val surname = book.author.trim().substringAfterLast(' ')
        val matching = publicCatalog.page(CatalogField.AUTHOR, surname, 0, fetchOnline = fetchOnline)
        return matching.editions.filter {
            it.id != book.id.removePrefix("lv-") &&
                it.author.split(", ").any { name -> bookAuthorKey(name) == bookAuthorKey(book.author) } &&
                !PublicAuthorLookup.sameWork(it.title, book.title)
        }.distinctBy { PublicAuthorLookup.key(it.title) }.take(12)
    }

    internal suspend fun preloadAuthor(book: Audiobook) {
        if (!authorLookupAllowed(book) || !hasAuthorName(book.author)) return
        kotlinx.coroutines.supervisorScope {
            awaitAll(
                async {
                    try {
                        val profile = PublicAuthorLookup.fetch(book.author, book.title) ?: return@async
                        val images = listOfNotNull(profile.portrait) + profile.works.mapNotNull { it.cover }.take(3)
                        for (url in images) context.imageLoader.execute(
                            ImageRequest.Builder(context).data(url).size(360).build(),
                        )
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Optional author data must never change playback. */ }
                },
                async {
                    try {
                        for (cover in authorEditions(book, fetchOnline = true).mapNotNull { it.cover }.take(3)) {
                            context.imageLoader.execute(ImageRequest.Builder(context).data(cover).size(360).build())
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Retry on the profile if requested. */ }
                },
            )
        }
    }

    internal suspend fun openCatalogEdition(edition: CatalogEdition): Audiobook = withContext(Dispatchers.IO) {
        if (!edition.playableInApp) throw BookException("Open the official LibriVox project for this edition.")
        val id = "lv-${edition.id}"
        book(id)?.let { return@withContext it }
        val loaded = publicCatalog.edition(edition.id)
        catalogLock.withLock {
            book(id) ?: save(loaded)
        }
    }

    suspend fun voices(language: String) = narration.voices(language)
    internal fun supportsTranslation(source: String, target: String) = narration.supportsTranslation(source, target)
    internal suspend fun modelsReady(source: String, target: String) = narration.modelsReady(source, target)
    suspend fun installModels(source: String, target: String, wifiOnly: Boolean) = narration.installModels(source, target, wifiOnly)

    internal suspend fun installedModels() = narration.installedModels()
    internal suspend fun installModel(language: String, wifiOnly: Boolean) = narration.installModel(language, wifiOnly)
    internal suspend fun removeModel(language: String) = narration.removeModel(language)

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
        synchronized(cacheFiles) {
            val file = if (book.isPdf) pdfFile(book, index, language, voice, pinned = true) else downloadFile(book, index)
            file !in removeWhenClosed && if (book.isPdf) pageReady(file) else file.isFile && file.length() > 0
        }

    internal fun isPagePrepared(book: Audiobook, index: Int, language: String, voice: String?): Boolean =
        pageReady(pdfFile(book, index, language, voice, pinned = true)) ||
            pageReady(pdfFile(book, index, language, voice, pinned = false))

    fun variant(language: String, voice: String?): String = "$language/${voice.orEmpty()}"

    internal fun preparedPage(book: Audiobook, index: Int, language: String, voice: String?): PreparedPage? {
        val pinned = pdfFile(book, index, language, voice, pinned = true)
        val cached = pdfFile(book, index, language, voice, pinned = false)
        val path = if (pageReady(pinned)) pinned else cached
        return readPrepared(path)
    }

    private fun readPrepared(path: File): PreparedPage? = if (!pageReady(path)) null else
        runCatching { json.decodeFromString<PreparedPage>(pageMeta(path).readText()) }.getOrNull()

    internal suspend fun sourcePage(book: Audiobook, index: Int): List<String> = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext()
        cachedSource(book, index)?.text ?: pdf.extractPage(book, index) { !job.isActive }.also {
            job.ensureActive()
            if (it.text.isEmpty()) throw BookException("Page ${index + 1} has no readable text. Choose another page.")
            writeLayer(sourceFile(book, index), json.encodeToString(it))
            trimTextLayers()
        }.text
    }

    internal suspend fun preparePassage(
        book: Audiobook, index: Int, part: Int, language: String, voice: String?, piece: Int? = null,
    ): File = withContext(Dispatchers.IO) {
        val paragraph = sourcePage(book, index).getOrNull(part)
            ?: throw BookException("This paragraph could not be found in the PDF.")
        val source = if (piece == null) paragraph else narrationPieces(paragraph, book.language).getOrNull(piece)
            ?: throw BookException("This passage could not be found in the PDF.")
        val output = passageFile(book, index, part, language, voice, source)
        passageLock.withLock {
            if (pageReady(output)) {
                output.setLastModified(System.currentTimeMillis())
                return@withLock output
            }
            val parent = requireNotNull(output.parentFile).apply { mkdirs() }
            if (parent.usableSpace < 80L * 1024 * 1024) throw BookException("Free up storage before preparing narration.")
            val staged = File.createTempFile("passage-", ".tmp", parent)
            val stagedMeta = File.createTempFile("passage-", ".tmp", parent)
            try {
                val sourceRanges = sentenceRanges(source, java.util.Locale.forLanguageTag(book.language))
                    .ifEmpty { listOf(source.indices) }
                val rendition = PdfRendition.parse(voice)
                val translatedUnits = translated(book, index, sourceRanges.map(source::substring), language, rendition)
                val spoken = translatedUnits.joinToString(" ")
                var spokenOffset = 0
                val spokenRanges = translatedUnits.map { unit ->
                    (spokenOffset until spokenOffset + unit.length).also { spokenOffset += unit.length + 1 }
                }
                val timing = if (rendition.mithi) {
                    val speaker = rendition.voice ?: throw BookException("Choose a Mithi Edge voice.")
                    nativePdf.synthesize(listOf(spoken), listOf(spokenRanges), language, speaker, staged)
                } else narration.synthesize(listOf(spoken), language, rendition.voice, staged, listOf(spokenRanges))
                val originalByStart = spokenRanges.mapIndexed { i, range -> range.first to sourceRanges[i] }.toMap()
                val sourceCues = timing.cues.mapNotNull { cue ->
                    if (cue.precision != TimingPrecision.SENTENCE) return@mapNotNull null
                    val range = originalByStart[cue.start] ?: return@mapNotNull null
                    cue.copy(start = range.first, end = range.last + 1)
                }
                var scanFrom = 0
                var sourceOffset: Int? = if (piece == null) 0 else null
                if (piece != null) {
                    for ((i, text) in narrationPieces(paragraph, book.language).take(piece + 1).withIndex()) {
                        val found = paragraph.indexOf(text, scanFrom)
                        if (found < 0) break
                        if (i == piece) sourceOffset = found
                        scanFrom = found + text.length
                    }
                }
                stagedMeta.writeText(json.encodeToString(PreparedPage(
                    listOf(source), timing.paragraphs, listOf(spoken), timing.cues,
                    timing.cues.maxOfOrNull(SpeechCue::precision) ?: TimingPrecision.PARAGRAPH,
                    sourceCues = sourceCues.takeIf { sourceOffset != null }.orEmpty(),
                    sourceOffset = sourceOffset ?: 0,
                )))
                currentCoroutineContext().ensureActive()
                if (!staged.renameTo(output) || !stagedMeta.renameTo(pageMeta(output))) {
                    throw BookException("The prepared passage couldn’t be saved.")
                }
                trimCache(output)
                output
            } finally {
                staged.delete()
                stagedMeta.delete()
            }
        }
    }

    internal suspend fun passageMetadata(book: Audiobook, cursor: BookCursor): PreparedPage? {
        val part = cursor.passage ?: return withContext(Dispatchers.IO) {
            preparedPage(book, cursor.index, cursor.language, cursor.voice)
        }
        return withContext(Dispatchers.IO) {
            val paragraph = cachedSourcePage(book, cursor.index)?.getOrNull(part) ?: return@withContext null
            val source = narrationPieces(paragraph, book.language).getOrNull(cursor.piece) ?: return@withContext null
            val file = passageFile(book, cursor.index, part, cursor.language, cursor.voice, source)
            readPrepared(file)
        }
    }

    internal suspend fun readPageSource(book: Audiobook, index: Int): List<String>? = withContext(Dispatchers.IO) {
        cachedSourcePage(book, index)
    }

    private fun cachedSourcePage(book: Audiobook, index: Int): List<String>? = cachedSource(book, index)?.text

    private fun cachedSource(book: Audiobook, index: Int): PdfSourcePage? {
        val file = sourceFile(book, index)
        return runCatching { json.decodeFromString<PdfSourcePage>(file.readText()) }.getOrNull()?.also {
            file.setLastModified(System.currentTimeMillis())
        }
    }

    private fun sourceFile(book: Audiobook, index: Int) =
        File(cache, "${book.id}/source/extract-2-${digest("${book.fingerprint}|${book.language}")}-$index.json")

    private fun passageFile(book: Audiobook, index: Int, part: Int, language: String, voice: String?, source: String) =
        File(cache, "${book.id}/speech/pass-v2-${cacheKey(book, language, voice)}-$index-$part-${digest(source)}.wav")

    internal fun audioDuration(file: File): Long = runCatching {
        java.io.RandomAccessFile(file, "r").use { input ->
            input.seek(28)
            val byteRate = Integer.reverseBytes(input.readInt()).toLong()
            input.seek(40)
            val bytes = Integer.reverseBytes(input.readInt()).toLong()
            if (byteRate > 0 && bytes > 0 && bytes <= input.length() - 44) bytes * 1000 / byteRate else 0L
        }
    }.getOrDefault(0L)

    internal suspend fun preparePage(
        book: Audiobook, index: Int, language: String, voice: String?, pinned: Boolean = false,
        shouldYield: () -> Boolean = { false },
    ): File =
        withContext(Dispatchers.IO) {
            prepareLock.withLock {
                val offline = pdfFile(book, index, language, voice, pinned = true)
                val temporary = pdfFile(book, index, language, voice, pinned = false)
                if (pageReady(offline)) {
                    if (pinned) synchronized(cacheFiles) { removeWhenClosed.remove(offline) }
                    return@withLock offline
                }
                if (!pinned && pageReady(temporary)) {
                    temporary.setLastModified(System.currentTimeMillis())
                    return@withLock temporary
                }
                if (shouldYield()) throw YieldOfflineNarration()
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
                        val source = sourcePage(book, index)
                        currentCoroutineContext().ensureActive()
                        val rendition = PdfRendition.parse(voice)
                        if (rendition.mithi) {
                            // Open the offline model once per page, not once for every paragraph.
                            val page = prepareMithiPage(book, index, source, language, rendition, staged, shouldYield)
                            stagedMeta.writeText(json.encodeToString(page))
                        } else {
                            val paragraphs = mutableListOf<String>()
                            val offsets = mutableListOf<Long>()
                            val cues = mutableListOf<SpeechCue>()
                            val sourceCues = mutableListOf<SpeechCue>()
                            WavPage(staged).use { wav ->
                                source.indices.forEach { part ->
                                    currentCoroutineContext().ensureActive()
                                    if (shouldYield()) throw YieldOfflineNarration()
                                    val clip = preparePassage(book, index, part, language, voice)
                                    val meta = readPrepared(clip)
                                    val spoken = meta?.narratedText?.singleOrNull()
                                        ?: throw BookException("The prepared narration couldn’t be read.")
                                    retainAudio(clip)
                                    try {
                                        val start = wav.durationMs
                                        offsets += start
                                        wav.append(clip)
                                        cues += meta?.cues.orEmpty().map { it.copy(paragraph = part, fromMs = start + it.fromMs, untilMs = start + it.untilMs) }
                                        sourceCues += meta?.sourceCues.orEmpty().map {
                                            it.copy(paragraph = part, fromMs = start + it.fromMs, untilMs = start + it.untilMs)
                                        }
                                        paragraphs += spoken
                                    } finally {
                                        releaseAudio(clip)
                                    }
                                }
                                wav.finish()
                            }
                            stagedMeta.writeText(json.encodeToString(PreparedPage(
                                source, offsets, paragraphs, cues, cues.maxOfOrNull(SpeechCue::precision) ?: TimingPrecision.PARAGRAPH,
                                sourceCues = sourceCues,
                            )))
                        }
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

    private suspend fun prepareMithiPage(
        book: Audiobook, index: Int, source: List<String>, language: String, rendition: PdfRendition,
        staged: File, shouldYield: () -> Boolean,
    ): PreparedPage {
        val speaker = rendition.voice ?: throw BookException("Choose a Mithi Edge voice.")
        val languageTag = java.util.Locale.forLanguageTag(book.language)
        val spoken = mutableListOf<String>()
        val translatedRanges = mutableListOf<List<IntRange>>()
        val sourceByStart = mutableListOf<Map<Int, IntRange>>()
        val originalRangesByParagraph = source.map { paragraph ->
            sentenceRanges(paragraph, languageTag).ifEmpty { listOf(paragraph.indices) }
        }
        val sourceUnits = source.mapIndexed { part, paragraph ->
            originalRangesByParagraph[part].map(paragraph::substring)
        }
        val translatedUnits = if (book.language == language) sourceUnits else {
            val files = sourceUnits.map { translationLayerFile(book, index, it, language, rendition) }
            translateUncachedParagraphs(
                sourceUnits,
                readCached = { readTextLayer(files[it]) },
                writeCached = { part, result -> writeLayer(files[part], json.encodeToString(result)) },
                translate = { batch ->
                    if (shouldYield()) throw YieldOfflineNarration()
                    if (rendition.indic) nativePdf.translate(batch, book.language, language)
                    else narration.translate(batch, book.language, language)
                },
            )
        }
        for ((part, units) in translatedUnits.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (shouldYield()) throw YieldOfflineNarration()
            val originalRanges = originalRangesByParagraph[part]
            var offset = 0
            val ranges = units.map { unit ->
                (offset until offset + unit.length).also { offset += unit.length + 1 }
            }
            spoken += units.joinToString(" ")
            translatedRanges += ranges
            sourceByStart += ranges.mapIndexed { i, range -> range.first to originalRanges[i] }.toMap()
        }
        if (shouldYield()) throw YieldOfflineNarration()
        val timing = nativePdf.synthesize(spoken, translatedRanges, language, speaker, staged)
        val original = timing.cues.mapNotNull { cue ->
            if (cue.precision != TimingPrecision.SENTENCE) return@mapNotNull null
            val range = sourceByStart.getOrNull(cue.paragraph)?.get(cue.start) ?: return@mapNotNull null
            cue.copy(start = range.first, end = range.last + 1)
        }
        return PreparedPage(source, timing.paragraphs, spoken, timing.cues,
            timing.cues.maxOfOrNull(SpeechCue::precision) ?: TimingPrecision.PARAGRAPH,
            sourceCues = original)
    }

    private suspend fun translated(
        book: Audiobook, index: Int, source: List<String>, language: String, rendition: PdfRendition,
    ): List<String> {
        if (book.language == language) return source
        val file = translationLayerFile(book, index, source, language, rendition)
        readTextLayer(file)?.takeIf { it.size == source.size && it.none(String::isBlank) }?.let { return it }
        val units = if (rendition.indic) nativePdf.translate(source, book.language, language)
            else narration.translate(source, book.language, language)
        return units.also { output ->
            if (output.size != source.size || output.any(String::isBlank)) {
                throw BookException("This passage couldn’t be translated. Try again or choose the original language.")
            }
            currentCoroutineContext().ensureActive()
            writeLayer(file, json.encodeToString(output))
        }
    }

    private fun translationLayerFile(
        book: Audiobook, index: Int, source: List<String>, language: String, rendition: PdfRendition,
    ): File {
        val dir = File(cache, "${book.id}/translations")
        val key = digest(json.encodeToString(source))
        return File(dir, "${rendition.identity.translationLayerKey(cacheKey(book, language, null))}-$index-$key.json")
    }

    private fun readTextLayer(file: File): List<String>? =
        runCatching { json.decodeFromString<List<String>>(file.readText()) }.getOrNull()?.also {
            file.setLastModified(System.currentTimeMillis())
        }

    private fun writeLayer(file: File, contents: String) {
        val dir = requireNotNull(file.parentFile).apply { mkdirs() }
        if (dir.usableSpace < 80L * 1024 * 1024) return
        val temp = File.createTempFile("text-", ".tmp", dir)
        try {
            temp.writeText(contents)
            temp.renameTo(file)
        } finally {
            temp.delete()
        }
    }

    suspend fun resolve(uri: Uri): Uri {
        val id = uri.authority ?: throw BookException("The audiobook is unavailable.")
        val index = uri.pathSegments.firstOrNull()?.toIntOrNull() ?: throw BookException("The chapter is unavailable.")
        val book = book(id) ?: throw BookException("The audiobook was removed.")
        if (index !in 0 until book.sectionCount) throw BookException("The chapter is unavailable.")
        return if (book.isPdf) {
            val language = uri.getQueryParameter("lang") ?: throw BookException("Choose a narration language.")
            val voice = uri.getQueryParameter("voice")
            val passage = uri.getQueryParameter("passage")?.toIntOrNull()
            Uri.fromFile(if (passage == null) preparePage(book, index, language, voice)
                else preparePassage(book, index, passage, language, voice, uri.getQueryParameter("piece")?.toIntOrNull() ?: 0))
        } else {
            val local = downloadFile(book, index)
            if (downloaded(book, index)) Uri.fromFile(local)
            else {
                val audio = book.sections[index].audio
                if (!LibriVox.approvedAudio(book, audio)) throw BookException("This recording is unavailable.")
                Uri.parse(audio)
            }
        }
    }

    suspend fun download(book: Audiobook, index: Int, update: (Long, Long?) -> Unit) = withContext(Dispatchers.IO) {
        val file = downloadFile(book, index)
        if (downloaded(book, index)) return@withContext
        val audio = book.sections[index].audio
        if (!LibriVox.approvedAudio(book, audio)) throw BookException("This recording is unavailable.")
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

    internal suspend fun offlineEstimate(book: Audiobook, language: String, voice: String?): Long? =
        withContext(Dispatchers.IO) {
            if (!book.isPdf) return@withContext null
            var ready = 0
            var sampled = 0
            var bytes = 0L
            offlineIndices(book, null).forEach { index ->
                if (downloaded(book, index, language, voice)) ready++
                if (sampled < 8) {
                    val pinned = pdfFile(book, index, language, voice, pinned = true)
                    val file = pinned.takeIf(::pageReady) ?: pdfFile(book, index, language, voice, pinned = false)
                    if (pageReady(file)) {
                        sampled++
                        bytes += file.length()
                    }
                }
            }
            if (sampled == 0) null else bytes / sampled * (offlineIndices(book, null).count() - ready)
        }

    suspend fun removeOffline(book: Audiobook) = withContext(Dispatchers.IO) {
        prepareLock.withLock {
            val directory = File(files, "offline/${book.id}")
            synchronized(cacheFiles) {
                directory.walkBottomUp().forEach { file ->
                    val audio = if (file.extension == "json") File(file.parentFile, file.nameWithoutExtension + ".wav") else file
                    if (audio !in openFiles) file.delete()
                    else removeWhenClosed.add(audio)
                }
            }
        }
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

    private fun trimCache(keep: File) = synchronized(cacheFiles) {
        val all = cache.walkTopDown().filter { it.isFile && it.extension == "wav" }.toList()
        var bytes = all.sumOf(File::length)
        for (candidate in all.sortedBy(File::lastModified)) {
            if (bytes <= 192L * 1024 * 1024) break
            if (candidate == keep || candidate in openFiles || candidate.name.startsWith("page-")) continue
            val length = candidate.length()
            if (candidate.delete()) {
                pageMeta(candidate).delete()
                bytes -= length
            }
        }
        trimTextLayers()
    }

    private fun trimTextLayers() {
        for ((layer, limit) in listOf("translations" to 12L, "source" to 24L)) {
            val entries = cache.walkTopDown().filter { it.extension == "json" && it.parentFile?.name == layer }.toList()
            var bytes = entries.sumOf(File::length)
            for (file in entries.sortedBy(File::lastModified)) {
                if (bytes <= limit * 1024 * 1024) break
                val length = file.length()
                if (file.delete()) bytes -= length
            }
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
        // Refresh temporary narration for sentence timing; keep existing offline downloads usable.
        val revision = if (pinned) "" else "read-v2-"
        return File(root, "${book.id}/$revision${cacheKey(book, language, voice)}-$index.wav")
    }

    private fun cacheKey(book: Audiobook, language: String, voice: String?): String {
        val input = "1|${book.fingerprint}|${book.language}|$language|${voice.orEmpty()}"
        return digest(PdfRendition.parse(voice).identity.speechMaterial(input))
    }

    private fun digest(input: String): String {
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
