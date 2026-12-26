package com.example.myapp.translate

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import com.example.myapp.ScreenHarness
import org.junit.Assert.assertEquals
import org.junit.Test

class LongPressTest : ScreenHarness() {
    private var lookups = 0
    private var clicks = 0
    private val text = "Un long texte à lire ".repeat(60)

    private fun result(hold: Long = 50, drag: Float = 0f): Pair<Int, Int> {
        lookups = 0
        clicks = 0
        press(60f, 700f, hold, drag)
        return lookups to clicks
    }

    @Test(timeout = 60_000)
    fun aCardStillOpensOnATap() {
        show {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Column(Modifier.clickable { clicks++ }) {
                    Text(text, Modifier.onLongPress(text, onRelease = false) { lookups++ }, fontSize = 30.sp)
                }
            }
        }
        assertEquals("tap", 0 to 1, result())
        assertEquals("long press", 1 to 0, result(hold = 900))
        assertEquals("scroll", 0 to 0, result(drag = -200f))
    }

    @Test(timeout = 60_000)
    fun aSelectionIsNotALookup() {
        show {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SelectionContainer {
                    Text(text, Modifier.onLongPress(text, onRelease = true) { lookups++ }, fontSize = 30.sp)
                }
            }
        }
        assertEquals("tap", 0 to 0, result())
        assertEquals("long press", 1 to 0, result(hold = 900))
        assertEquals("scroll", 0 to 0, result(drag = -200f))
        assertEquals("selection", 0 to 0, result(hold = 900, drag = 200f))
    }
}
