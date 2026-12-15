package com.aniket.melodify.app.data.audiobook

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
data class BookSection(
    val id: String,
    val title: String,
    val audio: String,
    val reader: String = "",
    val durationMs: Long? = null,
)

@Serializable
data class BookHeading(val page: Int, val title: String)

@Serializable
data class Audiobook(
    val id: String,
    val title: String,
    val author: String,
    val language: String,
    val document: String? = null,
    val fingerprint: String? = null,
    val pages: Int = 0,
    val firstReadablePage: Int = 0,
    val isbn: String = "",
    val headings: List<BookHeading> = emptyList(),
    val cover: String? = null,
    val voice: String? = null,
    val sections: List<BookSection> = emptyList(),
    val durationMs: Long? = null,
    val sourceUrl: String? = null,
    val synopsis: String? = null,
) {
    val isPdf: Boolean get() = document != null
    val sectionCount: Int get() = if (isPdf) pages else sections.size

    fun sectionTitle(index: Int): String = if (isPdf) {
        headings.firstOrNull { it.page == index }?.let { "${it.title} · Page ${index + 1}" } ?: "Page ${index + 1}"
    } else sections[index].title
}

@Entity(tableName = "books")
data class BookRecord(
    @androidx.room.PrimaryKey val id: String,
    val json: String,
    val imported: Boolean,
    val refreshedAt: Long,
)

@Entity(tableName = "book_progress")
data class BookProgress(
    @androidx.room.PrimaryKey val bookId: String,
    val section: Int,
    val positionMs: Long,
    val durationMs: Long,
    val speed: Float,
    val updatedAt: Long,
    val paragraph: Int = 0,
    val variant: String = "",
)

@Entity(tableName = "book_bookmarks")
data class BookBookmark(
    @androidx.room.PrimaryKey val id: String,
    val bookId: String,
    val section: Int,
    val paragraph: Int,
    val positionMs: Long,
    val variant: String,
)

@Dao
internal interface AudiobookDao {
    @Query("SELECT * FROM books ORDER BY refreshedAt DESC")
    fun observeBooks(): Flow<List<BookRecord>>

    @Query("SELECT * FROM books WHERE id = :id")
    suspend fun book(id: String): BookRecord?

    @Query("SELECT * FROM books WHERE imported = 1")
    suspend fun importedBooks(): List<BookRecord>

    @Upsert suspend fun saveBook(record: BookRecord)

    @Query("DELETE FROM books WHERE id = :id")
    suspend fun removeBook(id: String)

    @Query("SELECT * FROM book_progress ORDER BY updatedAt DESC")
    fun observeProgress(): Flow<List<BookProgress>>

    @Query("SELECT * FROM book_progress WHERE bookId = :id")
    suspend fun progress(id: String): BookProgress?

    @Upsert suspend fun saveProgress(progress: BookProgress)

    @Query("DELETE FROM book_progress WHERE bookId = :id")
    suspend fun removeProgress(id: String)

    @Query("SELECT * FROM book_bookmarks WHERE bookId = :id ORDER BY section, positionMs")
    fun observeBookmarks(id: String): Flow<List<BookBookmark>>

    @Upsert suspend fun saveBookmark(bookmark: BookBookmark)

    @Query("DELETE FROM book_bookmarks WHERE id = :id")
    suspend fun removeBookmark(id: String)

    @Query("DELETE FROM book_bookmarks WHERE bookId = :id")
    suspend fun removeBookmarks(id: String)
}

@Database(entities = [BookRecord::class, BookProgress::class, BookBookmark::class], version = 1, exportSchema = false)
internal abstract class AudiobookDatabase : RoomDatabase() {
    abstract fun books(): AudiobookDao
}

internal class BookException(message: String) : java.io.IOException(message)
