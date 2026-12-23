package com.example.myapp.journal

import org.junit.Assert.assertEquals
import org.junit.Test

class BodyBlocksTest {
    @Test
    fun drawnTablesGoAtTheirMarksAndUnplacedOnesAtTheEnd() {
        val blocks = bodyBlocks("Intro.\n\n[table 1]\n\nEnd.", listOf("data:a", "data:b"))
        assertEquals(
            listOf(
                BodyBlock.Text("Intro."),
                BodyBlock.Picture("data:a"),
                BodyBlock.Text("End."),
                BodyBlock.Picture("data:b")
            ),
            blocks
        )
    }

    @Test
    fun textTablesAreParsedWithoutTheSeparatorRow() {
        val blocks = bodyBlocks("Intro.\n| Model | Score |\n|---|---:|\n| **Neon** | 71 |\nEnd.", emptyList())
        assertEquals(
            listOf(
                BodyBlock.Text("Intro."),
                BodyBlock.Table(listOf(listOf("Model", "Score"), listOf("Neon", "71"))),
                BodyBlock.Text("End.")
            ),
            blocks
        )
    }

    @Test
    fun digitGroupsAreJoinedButSeparateNumbersAreNot() {
        assertEquals("5 052 km, 1 200 000 €", keepDigitGroups("5 052 km, 1 200 000 €"))
        assertEquals("in 2026 150 people", keepDigitGroups("in 2026 150 people"))
        assertEquals("3.5 000", keepDigitGroups("3.5 000"))
    }

    @Test
    fun quotedPostsTakeTheirAttributionAndCount() {
        val body = "Two replies.\n\n> First line\n> second line\n\n— akapadia4 · 412 points\n\n> Bare reply\n\n— bigmatty\n\n> No author\n\nEnd."
        assertEquals(
            listOf(
                BodyBlock.Text("Two replies."),
                BodyBlock.Quote("First line\nsecond line", "akapadia4", "412 points"),
                BodyBlock.Quote("Bare reply", "bigmatty"),
                BodyBlock.Quote("No author"),
                BodyBlock.Text("End.")
            ),
            bodyBlocks(body, emptyList())
        )
    }

    @Test
    fun aDashLineWithoutAQuoteStaysText() {
        assertEquals(listOf(BodyBlock.Text("— not an attribution")), bodyBlocks("— not an attribution", emptyList()))
    }

    @Test
    fun anAbTestAndItsVoteSurviveTheRoundTrip() {
        val raw = """{"date":"2026-12-17","headline":"H","sections":[{"id":"ia","title":"IA","kind":"fixed","items":[
            {"id":"ia-1","title":"T","summary":"s","body":"b","sources":[],"alt":{"test":"t","summary":"s2","body":"b2","tables":["data:x"]}}]}]}"""
        assertEquals(JournalAlt("t", "T", "s2", "b2", tables = listOf("data:x")), parseIssue(raw).sections[0].items[0].alt)
        val feedback = JournalFeedback(ab = mapOf("ia-1" to "b"))
        assertEquals(feedback, parseFeedback(feedback.toJson("2026-12-17")))
    }

    @Test
    fun visualsGoAtTheirMarksAndUnplacedOnesAtTheTop() {
        val visuals = mapOf(
            "image" to BodyBlock.Picture("https://a.fr/a.jpg", "A bridge."),
            "map" to BodyBlock.Picture("data:map"),
            "diagram" to BodyBlock.Picture("data:diagram")
        )
        assertEquals(
            listOf(
                visuals["image"],
                BodyBlock.Text("Intro."),
                visuals["map"],
                BodyBlock.Text("How it works."),
                visuals["diagram"]
            ),
            bodyBlocks("Intro.\n\n[map]\n\nHow it works.\n\n[diagram]", emptyList(), visuals)
        )
    }

    @Test
    fun aMarkWithoutItsTableStaysText() {
        assertEquals(listOf(BodyBlock.Text("[table 2]")), bodyBlocks("[table 2]", emptyList()))
    }
}
