package com.example.myapp

import com.example.myapp.cars.CarCounterScreen
import com.example.myapp.flashcards.DayAnswers
import com.example.myapp.flashcards.FlashcardStats
import com.example.myapp.flashcards.ListProgress
import com.example.myapp.flashcards.MatureSample
import com.example.myapp.flashcards.Maturity
import com.example.myapp.flashcards.StatsSheet
import org.junit.Test
import java.time.LocalDate

/** Draws screens into app/build/screens, to look at a change without the phone. Fails only when one crashes. */
class ScreensTest : ScreenHarness() {
    @Test(timeout = 60_000)
    fun flashcardStats() {
        for (dark in listOf(true, false)) {
            show(dark) { StatsSheet("Statistics", onDismiss = {}, loadStats = { stats() }) }
            save(if (dark) "stats_dark" else "stats_light", dialog = true)
        }
    }

    @Test(timeout = 60_000)
    fun cars() {
        show { CarCounterScreen(onBack = {}) }
        save("cars")
    }

    private fun stats(): FlashcardStats {
        val today = LocalDate.now().toEpochDay()
        val answers = listOf(12, 0, 30, 44, 25, 0, 0, 18, 52, 61, 40, 33, 8, 21)
        return FlashcardStats(
            totalCards = 640,
            dueCards = 37,
            totalWins = 2100,
            totalLosses = 480,
            maturity = mapOf(
                Maturity.New to 90, Maturity.Learning to 60, Maturity.Young to 210, Maturity.Mature to 240, Maturity.Mastered to 40
            ),
            forecast = listOf(37, 22, 41, 18, 9, 30, 26),
            answers = answers.mapIndexed { i, n -> DayAnswers(today - answers.lastIndex + i, wins = n * 4 / 5, losses = n - n * 4 / 5) },
            matureCurve = (0L..30L).map { MatureSample(today - 30 + it, 180 + (it * it / 9).toInt()) },
            lists = listOf(
                ListProgress("Anglais", 180, 95, 700, 120),
                ListProgress("Communes (petite couronne)", 123, 12, 160, 90),
                ListProgress("Drapeaux", 197, 173, 1240, 270),
                ListProgress("Birthdays", 14, 0, 0, 0)
            )
        )
    }
}
