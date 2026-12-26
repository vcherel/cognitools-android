package com.example.myapp.flashcards

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Query
import androidx.room.Room
import androidx.room.Transaction
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.myapp.calendar.CalendarDao
import com.example.myapp.calendar.CalendarItem
import com.example.myapp.gallery.PinnedMediaItem
import com.example.myapp.gallery.PinnedMediaItemDao
import com.example.myapp.notes.Note
import com.example.myapp.news.NewsDao
import com.example.myapp.news.NewsProgress
import com.example.myapp.news.NewsRead
import com.example.myapp.news.NewsSaved
import com.example.myapp.notes.NoteDao
import com.example.myapp.podcasts.PodcastDao
import com.example.myapp.podcasts.PodcastDownload
import com.example.myapp.podcasts.PodcastEpisodeProgress
import com.example.myapp.podcasts.PodcastFavorite
import com.example.myapp.podcasts.PodcastSeenEpisode
import com.example.myapp.reader.Book
import com.example.myapp.reader.BookDao
import kotlinx.coroutines.flow.Flow

data class CountRow(val listId: String, val c: Int)

@Dao
interface FlashcardDao {
    @Query("SELECT * FROM lists ORDER BY `order`")
    fun observeLists(): Flow<List<FlashcardList>>

    @Query("SELECT * FROM lists ORDER BY `order`")
    suspend fun getLists(): List<FlashcardList>

    @Query("SELECT * FROM lists WHERE id = :id")
    suspend fun getList(id: String): FlashcardList?

    @Query("SELECT * FROM cards WHERE listId = :listId")
    fun observeElements(listId: String): Flow<List<FlashcardElement>>

    @Query("SELECT * FROM cards WHERE listId = :listId")
    suspend fun getElements(listId: String): List<FlashcardElement>

    @Query("SELECT * FROM cards WHERE id = :id")
    suspend fun getElement(id: String): FlashcardElement?

    @Query("SELECT * FROM cards")
    fun observeAllElements(): Flow<List<FlashcardElement>>

    @Query("SELECT * FROM cards")
    suspend fun getAllElements(): List<FlashcardElement>

    // total count per list
    @Query("SELECT listId, COUNT(*) AS c FROM cards GROUP BY listId")
    fun observeTotalCounts(): Flow<List<CountRow>>

    // due count per list, computed in SQL (mirrors isDue: now - lastReview >= interval * 60000)
    @Query("""
        SELECT listId, COUNT(*) AS c FROM cards
        WHERE (:now - lastReview) >= interval * 60000
        GROUP BY listId
    """)
    fun observeDueCounts(now: Long): Flow<List<CountRow>>

    // The lists holding a card that needs a win (mirrors FlashcardElement.needsWin)
    @Query("SELECT DISTINCT listId FROM cards WHERE totalWins = 0 OR mustWin = 1")
    fun observeListsNeedingWin(): Flow<List<String>>

    @Upsert suspend fun upsertList(list: FlashcardList)
    @Upsert suspend fun upsertLists(lists: List<FlashcardList>)
    @Upsert suspend fun upsertElement(el: FlashcardElement)
    @Upsert suspend fun upsertElements(els: List<FlashcardElement>)
    // Cards are removed by the ON DELETE CASCADE foreign key.
    @Query("DELETE FROM lists WHERE id = :id") suspend fun deleteList(id: String)
    @Query("DELETE FROM cards WHERE id = :id") suspend fun deleteElement(id: String)

    @Query("SELECT image FROM cards WHERE image IS NOT NULL")
    suspend fun getImages(): List<String>

    @Query("DELETE FROM cards WHERE interval > :maxInterval AND listId NOT IN (:keepListIds)")
    suspend fun purgeMasteredCards(maxInterval: Int, keepListIds: List<String>)

    @Query("SELECT * FROM review_days")
    suspend fun getReviewDays(): List<ReviewDay>

    @Query("SELECT * FROM review_days WHERE listId = :listId")
    suspend fun getReviewDays(listId: String): List<ReviewDay>

    @Query("INSERT OR IGNORE INTO review_days (day, listId, wins, losses, mature) SELECT :day, id, 0, 0, 0 FROM lists")
    suspend fun openReviewDay(day: Long)

    @Query("""
        UPDATE review_days SET mature =
            (SELECT COUNT(*) FROM cards WHERE cards.listId = review_days.listId AND interval >= :matureMinutes)
        WHERE day = :day
    """)
    suspend fun countMature(day: Long, matureMinutes: Int)

    @Query("UPDATE review_days SET wins = wins + :wins, losses = losses + :losses WHERE day = :day AND listId = :listId")
    suspend fun addAnswers(day: Long, listId: String, wins: Int, losses: Int)

    /** Every list gets a row for the day, so summing a day's rows never misses one. */
    @Transaction
    suspend fun recordReviewDay(day: Long, listId: String? = null, wins: Int = 0, losses: Int = 0) {
        openReviewDay(day)
        if (listId != null) addAnswers(day, listId, wins, losses)
        countMature(day, MATURE_MINUTES)
    }
}

@Database(
    entities = [
        FlashcardList::class, FlashcardElement::class, Note::class, PinnedMediaItem::class,
        PodcastFavorite::class, PodcastSeenEpisode::class, PodcastEpisodeProgress::class,
        PodcastDownload::class, Book::class, NewsRead::class, NewsSaved::class,
        NewsProgress::class, CalendarItem::class, ReviewDay::class
    ],
    version = 27
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun calendarDao(): CalendarDao
    abstract fun flashcardDao(): FlashcardDao
    abstract fun noteDao(): NoteDao
    abstract fun pinnedMediaItemDao(): PinnedMediaItemDao
    abstract fun podcastDao(): PodcastDao
    abstract fun bookDao(): BookDao
    abstract fun newsDao(): NewsDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "flashcards.db"
                ).addMigrations(MIGRATION_24_25, MIGRATION_25_26, MIGRATION_26_27).build().also { instance = it }
            }
    }
}

private val MIGRATION_24_25 = object : Migration(24, 25) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `calendar_items` ADD COLUMN `repeatEvery` INTEGER NOT NULL DEFAULT 1")
    }
}

private val MIGRATION_25_26 = object : Migration(25, 26) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `cards` ADD COLUMN `mustWin` INTEGER NOT NULL DEFAULT 0")
    }
}

private val MIGRATION_26_27 = object : Migration(26, 27) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `review_days` (`day` INTEGER NOT NULL, `listId` TEXT NOT NULL, " +
                "`wins` INTEGER NOT NULL, `losses` INTEGER NOT NULL, `mature` INTEGER NOT NULL, " +
                "PRIMARY KEY(`day`, `listId`))"
        )
    }
}
