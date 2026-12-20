package com.example.myapp

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.svg.SvgDecoder
import coil3.video.VideoFrameDecoder
import com.example.myapp.calendar.CalendarReminders
import com.example.myapp.deezer.DeezerRepository
import com.example.myapp.flashcards.AppDatabase
import com.example.myapp.flashcards.FlashcardRepository
import com.example.myapp.journal.JournalRepository
import com.example.myapp.mail.MailRepository
import com.example.myapp.news.NEWS_READ_RETENTION_DAYS
import com.example.myapp.news.NewsRepository
import com.example.myapp.notes.ClaudeNoteSync
import com.example.myapp.notes.NOTES_TRASH_RETENTION_DAYS
import com.example.myapp.notes.NotesLists
import com.example.myapp.podcasts.PodcastRepository
import com.example.myapp.recipes.RecipeRepository
import com.example.myapp.notes.TodoReminder
import com.example.myapp.notes.ensureTodoSections
import com.example.myapp.workout.WorkoutReminder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class MyApplication : Application(), SingletonImageLoader.Factory {
    val flashcardRepository: FlashcardRepository by lazy { FlashcardRepository(this) }
    val deezerRepository: DeezerRepository by lazy { DeezerRepository(this) }
    val podcastRepository: PodcastRepository by lazy { PodcastRepository(this) }
    val newsRepository: NewsRepository by lazy { NewsRepository(this) }
    val mailRepository: MailRepository by lazy { MailRepository(this) }
    val journalRepository: JournalRepository by lazy { JournalRepository(this) }
    val recipeRepository: RecipeRepository by lazy { RecipeRepository(this) }
    val claudeNoteSync: ClaudeNoteSync by lazy { ClaudeNoteSync(this) }
    lateinit var notesLists: NotesLists
        private set

    override fun onCreate() {
        super.onCreate()
        notesLists = NotesLists(AppDatabase.get(this).noteDao(), CoroutineScope(SupervisorJob() + Dispatchers.IO))
        // Created now so they start watching the notes the laptop reads.
        recipeRepository
        claudeNoteSync
        CoroutineScope(Dispatchers.IO).launch {
            // The gallery trash is MediaStore's, which Android empties on its own.
            val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(NOTES_TRASH_RETENTION_DAYS.toLong())
            AppDatabase.get(this@MyApplication).noteDao().purgeExpiredTrashedNotes(cutoff)
            WorkoutReminder.reschedule(this@MyApplication)
            ensureTodoSections(this@MyApplication)
            TodoReminder.rescheduleAll(this@MyApplication)
            CalendarReminders.refresh(this@MyApplication)
            flashcardRepository.seedAndPurge()
            flashcardRepository.primeListsWithCounts()
            // Reads the saved discoveries batch off disk right away (no network), so the card on the
            // music screen is already there on the first frame instead of popping in a moment later.
            deezerRepository.discoveries.prime()
            // Heard episodes keep nothing on disk: their cached stream and their download go.
            runCatching { podcastRepository.purgeHeardFromCache() }
            // Read news articles, and the position an unfinished one was left at, are only
            // remembered long enough for the feeds to move past them.
            val newsCutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(NEWS_READ_RETENTION_DAYS.toLong())
            AppDatabase.get(this@MyApplication).newsDao().run {
                purgeReadBefore(newsCutoff)
                purgeProgressBefore(newsCutoff)
            }
            // Collects for as long as the process lives, so nothing placed after it would ever run.
            flashcardRepository.followBirthdays()
        }
    }

    // Lets Coil (used by the gallery tool) decode a video's first frame as its thumbnail,
    // the same way it decodes an image, and draw the SVG charts some journal items carry.
    // Remote images (Deezer covers, journal pictures) go out with the app's User-Agent: Wikimedia refuses OkHttp's default one with a 403.
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(
                    OkHttpNetworkFetcherFactory(callFactory = {
                        OkHttpClient.Builder()
                            .addInterceptor { chain ->
                                chain.proceed(chain.request().newBuilder().header("User-Agent", USER_AGENT).build())
                            }
                            .build()
                    }),
                )
                add(VideoFrameDecoder.Factory())
                add(SvgDecoder.Factory())
            }
            .build()
}

// The app wide singletons, reachable from any Context instead of casting at every call site.
val Context.flashcardRepository: FlashcardRepository
    get() = (applicationContext as MyApplication).flashcardRepository

val Context.deezerRepository: DeezerRepository
    get() = (applicationContext as MyApplication).deezerRepository

val Context.podcastRepository: PodcastRepository
    get() = (applicationContext as MyApplication).podcastRepository

val Context.newsRepository: NewsRepository
    get() = (applicationContext as MyApplication).newsRepository

val Context.notesLists: NotesLists
    get() = (applicationContext as MyApplication).notesLists

val Context.mailRepository: MailRepository
    get() = (applicationContext as MyApplication).mailRepository

val Context.journalRepository: JournalRepository
    get() = (applicationContext as MyApplication).journalRepository

val Context.recipeRepository: RecipeRepository
    get() = (applicationContext as MyApplication).recipeRepository

val Context.claudeNoteSync: ClaudeNoteSync
    get() = (applicationContext as MyApplication).claudeNoteSync
