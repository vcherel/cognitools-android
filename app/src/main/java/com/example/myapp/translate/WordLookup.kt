package com.example.myapp.translate

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import com.example.myapp.AppTheme
import com.example.myapp.LocalIsDarkMode
import com.example.myapp.ThemeManager

private fun isWordChar(c: Char): Boolean = c.isLetter() || c == '\'' || c == '’' || c == '-'

/** The whole word around [offset], or null when the long press landed between words. */
internal fun wordAt(text: String, offset: Int): String? {
    if (offset !in text.indices || !isWordChar(text[offset])) return null
    var start = offset
    while (start > 0 && isWordChar(text[start - 1])) start--
    var end = offset
    while (end < text.length && isWordChar(text[end])) end++
    return text.substring(start, end).trim('\'', '’', '-').takeIf { it.isNotBlank() }
}

/** [WordLookupSheet] in the language the translator is set to. */
@Composable
fun WordLookup(word: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val target by remember { TranslateStore.target(context) }.collectAsState(initial = null)
    target?.let { WordLookupSheet(word = word, target = it, onDismiss = onDismiss) }
}

/**
 * A Text whose words are looked up by a long press. Inside a SelectionContainer the same press selects
 * the word, so there ([selectable]) the lookup waits for the finger to lift, and dragging only selects.
 */
@Composable
fun LookupText(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    maxLines: Int = Int.MAX_VALUE,
    selectable: Boolean = false
) {
    val haptics = LocalHapticFeedback.current
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var word by remember { mutableStateOf<String?>(null) }

    Text(
        text = text,
        style = style,
        color = color,
        fontWeight = fontWeight,
        maxLines = maxLines,
        onTextLayout = { layout = it },
        modifier = modifier.onLongPress(text, onRelease = selectable) { position ->
            val pressed = layout?.let { wordAt(text.text, it.getOffsetForPosition(position)) }
            if (pressed != null) {
                if (!selectable) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                word = pressed
            }
        }
    )
    word?.let { WordLookup(it, onDismiss = { word = null }) }
}

@Composable
fun LookupText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    maxLines: Int = Int.MAX_VALUE,
    selectable: Boolean = false
) = LookupText(remember(text) { AnnotatedString(text) }, modifier, style, color, fontWeight, maxLines, selectable)

/**
 * A long press that leaves taps to whatever is around it, such as a card that opens on a tap:
 * detectTapGestures would take those too. With [onRelease] a press that turns into a drag is ignored.
 */
internal fun Modifier.onLongPress(key: Any, onRelease: Boolean, action: (Offset) -> Unit): Modifier =
    pointerInput(key, onRelease) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            fun moved(change: PointerInputChange) =
                (change.position - down.position).getDistance() > viewConfiguration.touchSlop

            val ended = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                do {
                    val changes = awaitPointerEvent(PointerEventPass.Initial).changes
                } while (changes.size == 1 && changes.all { it.pressed && !moved(it) })
                true
            }
            if (ended != null) return@awaitEachGesture

            if (!onRelease) action(down.position)
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                if (onRelease && moved(change)) break
                if (!onRelease || !change.pressed) change.consume()
                if (!change.pressed) {
                    if (onRelease) action(down.position)
                    break
                }
            }
        }
    }

/** "Translate" in the menu of a text selected in a mail, whose WebView gives its words to nothing else. */
class TranslateSelectionActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.trim()
        if (text.isNullOrEmpty()) {
            finish()
            return
        }
        val themeManager = ThemeManager(applicationContext)
        enableEdgeToEdge()
        setContent {
            val isDarkMode = themeManager.isDarkMode.collectAsState(initial = null).value ?: return@setContent
            AppTheme(isDarkMode = isDarkMode) {
                CompositionLocalProvider(LocalIsDarkMode provides isDarkMode) {
                    WordLookup(text, onDismiss = { finish() })
                }
            }
        }
    }
}
