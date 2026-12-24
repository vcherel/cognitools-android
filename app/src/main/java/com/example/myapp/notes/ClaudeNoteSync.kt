package com.example.myapp.notes

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.myapp.AppSnackbar
import com.example.myapp.BACKGROUND_SEND_DELAY_MS
import com.example.myapp.claudeNoteSync
import com.example.myapp.deezerRepository
import com.example.myapp.flashcards.AppDatabase
import com.example.myapp.mailRepository
import com.example.myapp.notesLists
import com.example.myapp.plural
import com.example.myapp.retryUntilSent
import com.example.myapp.writeAtomically
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The Claude note's round trip with the laptop's `/claude-note` skill (~/Documents/Code/daily-journal).
 * The note goes to the mailbox's Journal folder a few seconds after it changes (retried until it
 * goes through, and sent at once when the app goes to the background); the skill answers
 * with the lines it solved, one `claude_solved_<time>.json` per send. They leave the note, and their
 * files the mailbox, each time the app comes to the front and right after a new version is installed.
 */
class ClaudeNoteSync(context: Context) {
    private val appContext = context.applicationContext
    private val sentFile = File(appContext.filesDir, "claude_note_sent.json")
    private val logsSentFile = File(appContext.filesDir, "music_logs_sent.txt")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val uploadLock = Mutex()
    private val solvedLock = Mutex()
    @Volatile private var latest: String? = null

    // Main thread only: the note editor on screen, and whether a removal is waiting for it.
    private var editor: NoteEditorState? = null
    private var postponed = false

    init {
        scope.launch {
            appContext.notesLists.notes.filterNotNull()
                .map { notes -> notes.firstOrNull { it.title.trim().equals(CLAUDE_NOTE_TITLE, ignoreCase = true) } }
                .filterNotNull()
                .map { it.content }
                .distinctUntilChanged()
                .collectLatest { content ->
                    latest = content
                    delay(UPLOAD_DELAY_MS)
                    retryUntilSent { upload(content) }
                }
        }
    }

    /** Sends the note now, as the app goes to the background: the process may die before the delay ends. */
    fun sendNow() {
        scope.launch {
            delay(BACKGROUND_SEND_DELAY_MS)
            latest?.let { runCatching { upload(it) } }
        }
    }

    /** Sends the note unless the mailbox already holds this exact text, and the music logs with it. */
    suspend fun upload(content: String) = uploadLock.withLock {
        val snapshot = JSONObject().put("content", content).toString()
        if (sentFile.exists() && sentFile.readText() == snapshot) return@withLock
        appContext.mailRepository.putFile(FOLDER, SNAPSHOT_NAME, snapshot)
        sentFile.writeAtomically(snapshot)
        uploadMusicLogs()
    }

    /** The Music tool's error and crossfade logs, so the skill reads them without the phone plugged in. */
    private suspend fun uploadMusicLogs() {
        val repo = appContext.deezerRepository
        val logs = JSONObject()
            .put(repo.errorLog.fileName, repo.errorLog.readLines().joinToString("\n"))
            .put(repo.crossfadeLog.fileName, repo.crossfadeLog.readLines().joinToString("\n"))
            .toString()
        val hash = logs.hashCode().toString()
        if (logsSentFile.exists() && logsSentFile.readText() == hash) return
        appContext.mailRepository.putFile(FOLDER, LOGS_NAME, logs)
        logsSentFile.writeAtomically(hash)
    }

    /** [removeSolved] in the background, silent when it fails: the next app opening tries again. */
    fun removeSolvedInBackground() {
        scope.launch { runCatching { removeSolved() } }
    }

    /**
     * Takes the lines the laptop solved out of the note, then deletes their files from the mailbox
     * and sends the note's new text. A failed delete is harmless: the next run finds the lines
     * already removed. A note being typed in is left alone, files included, until the editor is done.
     */
    suspend fun removeSolved() {
        if (!solvedLock.tryLock()) return
        try {
            val note = appContext.notesLists.notes.filterNotNull().first()
                .firstOrNull { it.title.trim().equals(CLAUDE_NOTE_TITLE, ignoreCase = true) } ?: return
            val files = appContext.mailRepository.readFiles(FOLDER, SOLVED_PREFIX, emptyMap())
            if (files.isEmpty()) return
            val solved = files.toSortedMap().values.flatMap { json ->
                val array = JSONObject(json).getJSONArray("lines")
                List(array.length()) { array.getString(it) }
            }
            val (content, removed) = withContext(Dispatchers.Main) { applySolved(note.id, solved) } ?: return
            if (removed > 0) AppSnackbar.show("$removed solved line${plural(removed)} removed")
            appContext.mailRepository.deleteFiles(FOLDER, files.keys)
            upload(content)
        } finally {
            solvedLock.unlock()
        }
    }

    // The note's text without the solved lines and how many went, null when it has to wait. An open
    // editor holds the text itself and would write the old one back over a change made under it.
    private suspend fun applySolved(noteId: String, solved: List<String>): Pair<String, Int>? {
        editor?.takeIf { it.id == noteId }?.let { open ->
            return open.removeSolved(solved).also { postponed = it == null }
        }
        val dao = AppDatabase.get(appContext).noteDao()
        val note = dao.getNote(noteId) ?: return null
        val result = withSolvedRemoved(note.content, solved)
        if (result.second > 0) dao.upsertNote(note.copy(content = result.first))
        return result
    }

    fun editorOpened(state: NoteEditorState) {
        editor = state
    }

    fun editorClosed(state: NoteEditorState) {
        if (editor === state) editor = null
        retryPostponed()
    }

    /** Runs the removal that found the note being typed in, now that it no longer is. */
    fun retryPostponed() {
        if (!postponed) return
        postponed = false
        removeSolvedInBackground()
    }

    private companion object {
        const val FOLDER = "Journal"
        const val SNAPSHOT_NAME = "claude_note.json"
        const val LOGS_NAME = "music_logs.json"
        const val SOLVED_PREFIX = "claude_solved_"
        const val UPLOAD_DELAY_MS = 5_000L
    }
}

/** Removes the solved lines as soon as a new version of the app is installed. */
class ClaudeNoteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                runCatching { app.claudeNoteSync.removeSolved() }
            } finally {
                pending.finish()
            }
        }
    }
}

/**
 * [content] without the first line equal to each of [solved] (spaces at either end ignored), and how
 * many went. A removal that leaves two blank lines side by side drops one of them.
 */
fun withSolvedRemoved(content: String, solved: List<String>): Pair<String, Int> {
    val lines = content.split("\n").toMutableList()
    var removed = 0
    for (target in solved.map { it.trim() }.filter { it.isNotEmpty() }) {
        val index = lines.indexOfFirst { it.trim() == target }
        if (index < 0) continue
        lines.removeAt(index)
        removed++
        if (index in 1 until lines.size && lines[index - 1].isBlank() && lines[index].isBlank()) lines.removeAt(index)
    }
    return lines.joinToString("\n") to removed
}
