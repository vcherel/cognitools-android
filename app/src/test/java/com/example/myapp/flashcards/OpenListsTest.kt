package com.example.myapp.flashcards

import org.junit.Assert.assertEquals
import org.junit.Test

class OpenListsTest {
    private val birthdays = "builtin-birthdays-v1"
    private val order = listOf("handmade", birthdays, "builtin-capitals-v1", "builtin-flags-v1")

    private fun open(vararg needingWin: String, hidePersonal: Boolean = false) =
        FlashcardRepository.openListIds(order, needingWin.toSet(), hidePersonal)

    @Test
    fun everythingOpensWhenNoCardNeedsAWin() {
        assertEquals(order, open())
    }

    @Test
    fun aBirthdayNeedingAWinClosesTheListsBelow() {
        assertEquals(listOf("handmade", birthdays), open(birthdays, "builtin-capitals-v1"))
    }

    @Test
    fun aHandmadeListClosesTheListsBelowToo() {
        assertEquals(listOf("handmade"), open("handmade", birthdays))
    }

    @Test
    fun hiddenPersonalListsCloseNothing() {
        assertEquals(
            listOf("handmade", birthdays, "builtin-capitals-v1"),
            open("handmade", birthdays, "builtin-capitals-v1", hidePersonal = true)
        )
    }
}
