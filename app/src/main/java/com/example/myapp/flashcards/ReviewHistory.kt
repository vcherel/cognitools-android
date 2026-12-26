package com.example.myapp.flashcards

import androidx.room.Entity

/** One list's day: the answers given, and how many of its cards were mature at the end of it. */
@Entity(tableName = "review_days", primaryKeys = ["day", "listId"])
data class ReviewDay(
    /** Days since 1970, local time. */
    val day: Long,
    val listId: String,
    val wins: Int = 0,
    val losses: Int = 0,
    val mature: Int = 0
)

/** From this wait on a card counts as learned, see [Maturity.Mature]. */
const val MATURE_MINUTES = 21 * 24 * 60

data class DayAnswers(val day: Long, val wins: Int, val losses: Int) {
    val total: Int get() = wins + losses
    val winRate: Float? get() = if (total == 0) null else wins.toFloat() / total
}

/** The answers of each of the last [days] days, today last, the days without any at zero. */
fun dailyAnswers(history: List<ReviewDay>, today: Long, days: Int = 14): List<DayAnswers> {
    val byDay = history.groupBy { it.day }
    return (today - days + 1..today).map { day ->
        val rows = byDay[day].orEmpty()
        DayAnswers(day, rows.sumOf { it.wins }, rows.sumOf { it.losses })
    }
}

data class MatureSample(val day: Long, val count: Int)

/** The mature cards on each day the app recorded, oldest first. */
fun matureCurve(history: List<ReviewDay>): List<MatureSample> =
    history.groupBy { it.day }.map { (day, rows) -> MatureSample(day, rows.sumOf { it.mature }) }.sortedBy { it.day }

data class ListProgress(val name: String, val total: Int, val mature: Int, val wins: Int, val losses: Int) {
    val matureShare: Float get() = if (total == 0) 0f else mature.toFloat() / total
    val winRate: Float? get() = if (wins + losses == 0) null else wins.toFloat() / (wins + losses)
}

/** Each list that holds cards, in the lists screen's order. */
fun listProgress(lists: List<FlashcardList>, cards: List<FlashcardElement>): List<ListProgress> {
    val byList = cards.groupBy { it.listId }
    return lists.mapNotNull { list ->
        val own = byList[list.id] ?: return@mapNotNull null
        ListProgress(
            name = list.name,
            total = own.size,
            mature = own.count { it.interval >= MATURE_MINUTES },
            wins = own.sumOf { it.totalWins },
            losses = own.sumOf { it.totalLosses }
        )
    }
}
