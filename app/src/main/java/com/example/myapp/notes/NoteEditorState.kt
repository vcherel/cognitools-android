package com.example.myapp.notes

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.TextRange
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** The note as it stood at a save: what the autosave compares against and what undo steps back to. */
private data class NoteSnapshot(val title: String, val content: String)

// Whether the current edit session added a fake blank line at the top and/or the bottom of the
// content, to give room to type before the first line or after the last.
private data class EditPadding(val top: Boolean = false, val bottom: Boolean = false) {
    val any: Boolean get() = top || bottom
}

/**
 * The note being edited: its text, its row in the database, the autosave, the undo stack and the
 * PIN gate. [NoteEditorScreen] owns the layout and reads everything about the note itself here.
 */
@Stable
class NoteEditorState(noteId: String, private val dao: NoteDao, private val scope: CoroutineScope) {
    private val isNew = noteId == "new"
    val id: String = if (isNew) UUID.randomUUID().toString() else noteId

    val titleFieldState = TextFieldState()
    val textFieldState = TextFieldState()

    /** True while the raw text field is up, false while the read-only view is showing. */
    var isEditing by mutableStateOf(isNew)
        private set

    var locked by mutableStateOf(false)
        private set

    /** A note locked when it was opened stays behind the PIN dialog until it is entered. */
    var pinNeeded by mutableStateOf(false)
        private set

    private var color = 0

    // Null until the note is loaded; guards the autosave against saving too early.
    private var lastSaved by mutableStateOf<NoteSnapshot?>(if (isNew) NoteSnapshot("", "") else null)

    // Snapshots to step back through with the undo button.
    private val undoStack = mutableStateListOf<NoteSnapshot>()

    // Snapshots undo stepped away from, for the redo button. Any new edit empties it.
    private val redoStack = mutableStateListOf<NoteSnapshot>()

    private var editPadding by mutableStateOf(EditPadding())

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    private val title: String get() = titleFieldState.text.toString()

    private val isTodoNote: Boolean get() = title.trim().equals(TODO_LIST_TITLE, ignoreCase = true)

    // The content without the edit padding and the Todo list's empty checkboxes: the only form that
    // is ever saved, compared or put on the undo stack, so the fake lines can't leak into the note
    // however the editor is left.
    private val content: String
        get() {
            var text = textFieldState.text.toString()
            if (editPadding.bottom && text.endsWith("\n")) text = text.dropLast(1)
            if (editPadding.top && text.startsWith("\n")) text = text.drop(1)
            return if (isTodoNote) withoutEmptyCheckboxes(text) else text
        }

    private fun snapshot() = NoteSnapshot(title, content)

    private fun currentNote() = Note(
        id = id,
        title = title,
        content = content,
        updatedAt = System.currentTimeMillis(),
        color = color,
        locked = locked
    )

    /** Reads the note in, and opens straight into edit mode when the caller asked for a caret. */
    suspend fun load(initialEditOffset: Int) {
        if (isNew) return
        val note = dao.getNote(id)
        titleFieldState.setTextAndPlaceCursorAtEnd(note?.title.orEmpty())
        textFieldState.setTextAndPlaceCursorAtEnd(note?.content.orEmpty())
        color = note?.color ?: 0
        locked = note?.locked == true
        pinNeeded = locked
        lastSaved = snapshot()
        if (initialEditOffset >= 0) enterEditAt(initialEditOffset)
    }

    fun pinEntered() {
        pinNeeded = false
    }

    /**
     * Debounced autosave while typing. Tracked via snapshotFlow rather than a LaunchedEffect key so
     * typing doesn't force the whole editor to recompose just to keep the key up to date.
     */
    suspend fun autosave() {
        snapshotFlow { snapshot() }
            .distinctUntilChanged()
            .collectLatest { current ->
                if (lastSaved == null || current == lastSaved) return@collectLatest
                delay(600)
                // Checked again: leaving edit mode mid-delay saves through saveNow, and saving the
                // same snapshot twice would put a no-op step on the undo stack.
                if (current == lastSaved) return@collectLatest
                if (current.title.isNotBlank() || current.content.isNotBlank()) {
                    pushUndo()
                    dao.upsertNote(currentNote())
                    lastSaved = current
                }
            }
    }

    // Pushes the last saved snapshot onto the undo stack before a new edit replaces it.
    private fun pushUndo() {
        val previous = lastSaved ?: return
        undoStack.add(previous)
        if (undoStack.size > 50) undoStack.removeAt(0)
        redoStack.clear()
    }

    // Puts text in the content field, wrapped in the edit padding still in effect, with the Todo
    // list's empty checkboxes while editing.
    private fun showContent(text: String) {
        val shown = if (isEditing && isTodoNote) withTodoPlaceholders(text, 0).first else text
        val padded = (if (editPadding.top) "\n" else "") + shown + (if (editPadding.bottom) "\n" else "")
        textFieldState.edit { replace(0, length, padded) }
    }

    private fun save() {
        val note = currentNote()
        scope.launch { dao.upsertNote(note) }
    }

    // Saves pending changes right away, e.g. when leaving the edit mode.
    private fun saveNow() {
        if (lastSaved == null) return
        val current = snapshot()
        if (current == lastSaved) return
        if (current.title.isNotBlank() || current.content.isNotBlank()) {
            pushUndo()
            lastSaved = current
            save()
        }
    }

    /** Immediate save for changes made from the view mode (checkbox toggles, reorders). */
    fun saveContent(newText: String) {
        showContent(newText)
        if (snapshot() == lastSaved) return
        pushUndo()
        lastSaved = snapshot()
        save()
    }

    /**
     * Takes the lines the laptop [solved] out of the note: its new text and how many went, or null
     * while the note is loading or being typed in.
     */
    fun removeSolved(solved: List<String>): Pair<String, Int>? {
        if (lastSaved == null || isEditing) return null
        val result = withSolvedRemoved(content, solved)
        if (result.second > 0) saveContent(result.first)
        return result
    }

    /** Steps back to the previous snapshot on the undo stack, one step per call. */
    fun undo() {
        if (undoStack.isEmpty()) return
        redoStack.add(snapshot())
        restore(undoStack.removeAt(undoStack.size - 1))
    }

    /** Steps forward again through what undo stepped back from, one step per call. */
    fun redo() {
        if (redoStack.isEmpty()) return
        undoStack.add(snapshot())
        restore(redoStack.removeAt(redoStack.size - 1))
    }

    private fun restore(target: NoteSnapshot) {
        titleFieldState.edit { replace(0, length, target.title) }
        showContent(target.content)
        lastSaved = target
        save()
    }

    /**
     * Persists a lock/unlock toggle right away. An empty new note has nothing to save yet; the flag
     * rides along on the next autosave once it has content.
     */
    fun persistLock(newLocked: Boolean) {
        locked = newLocked
        if (lastSaved != null && (titleFieldState.text.isNotBlank() || textFieldState.text.isNotBlank())) {
            lastSaved = snapshot()
            save()
        }
    }

    /**
     * Enters edit mode with the caret at [offset] in the content, padding the note first so there is
     * room to type before the first line or after the last.
     */
    fun enterEditAt(offset: Int) {
        val padded = padForEditing(offset)
        textFieldState.edit { selection = TextRange(padded.coerceIn(0, length)) }
        isEditing = true
    }

    /** While editing, back validates the note and shows the view; otherwise it leaves the screen. */
    fun goBack(onLeave: () -> Unit) {
        if (!isEditing) {
            finish(onLeave)
            return
        }
        stripEditPadding()
        saveNow()
        isEditing = false
    }

    // Saves or deletes the note on the way out: one left empty was never really written.
    private fun finish(onLeave: () -> Unit) {
        scope.launch {
            if (lastSaved != null) {
                val current = snapshot()
                if (current.title.isBlank() && current.content.isBlank()) {
                    dao.deleteNote(id)
                } else if (current != lastSaved) {
                    dao.upsertNote(currentNote())
                }
            }
            onLeave()
        }
    }

    // Inserts a blank line above/below the content if the first/last line isn't already room to type
    // (blank, or the Todo list's empty checkbox), plus the Todo list's empty checkboxes, and shifts
    // caretOffset to account for the lines added above it. Both are invisible to snapshots, so they
    // never get autosaved or land on the undo stack.
    private fun padForEditing(caretOffset: Int): Int {
        editPadding = EditPadding()
        val original = textFieldState.text.toString()
        val todo = isTodoNote
        val (text, caret) = if (todo) withTodoPlaceholders(original, caretOffset) else original to caretOffset
        if (text.isEmpty()) return caret
        fun isRoom(line: String) = line.isEmpty() || (todo && line == UNCHECKED_PREFIX)
        val padding = EditPadding(
            top = !isRoom(text.substringBefore('\n')),
            bottom = !isRoom(text.substringAfterLast('\n'))
        )
        if (!padding.any && text == original) return caret
        editPadding = padding
        textFieldState.edit {
            replace(0, length, (if (padding.top) "\n" else "") + text + (if (padding.bottom) "\n" else ""))
        }
        return if (padding.top) caret + 1 else caret
    }

    // Removes the fake lines added by padForEditing, but only the ones still empty; anything the
    // user typed into them is kept.
    private fun stripEditPadding() {
        val stripped = content
        editPadding = EditPadding()
        if (stripped != textFieldState.text.toString()) {
            textFieldState.edit { replace(0, length, stripped) }
        }
    }
}

@Composable
fun rememberNoteEditorState(noteId: String, initialEditOffset: Int, dao: NoteDao): NoteEditorState {
    val scope = rememberCoroutineScope()
    val state = remember { NoteEditorState(noteId, dao, scope) }
    LaunchedEffect(Unit) { state.load(initialEditOffset) }
    LaunchedEffect(Unit) { state.autosave() }
    return state
}
