package com.example.myapp.flashcards

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsSheet(
    title: String,
    onDismiss: () -> Unit,
    loadStats: suspend () -> FlashcardStats
) {
    var stats by remember { mutableStateOf<FlashcardStats?>(null) }

    LaunchedEffect(Unit) { stats = loadStats() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(20.dp))

            val s = stats
            if (s == null) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(80.dp),
                    contentAlignment = Alignment.Center
                ) { CircularProgressIndicator() }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    StatSummaryItem("Total", s.totalCards.toString())
                    StatSummaryItem("To review", s.dueCards.toString())
                    StatSummaryItem(
                        "Rate",
                        if (s.winRate < 0) "-" else "${(s.winRate * 100).toInt()}%"
                    )
                }

                if (s.totalCards > 0) {
                    Spacer(Modifier.height(24.dp))
                    Text("Coming up", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(8.dp))
                    ForecastChart(s.forecast)

                    Spacer(Modifier.height(24.dp))
                    Text("Maturity", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(8.dp))
                    MaturityBar(s.maturity)

                    Spacer(Modifier.height(24.dp))
                    Text("Answers per day", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(8.dp))
                    AnswersChart(s.answers)

                    Spacer(Modifier.height(24.dp))
                    Text("Cards learned", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(8.dp))
                    MatureCurve(s.matureCurve)

                    if (s.lists.isNotEmpty()) {
                        Spacer(Modifier.height(24.dp))
                        Text("Lists", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(8.dp))
                        s.lists.forEach { ListProgressRow(it) }
                    }
                }
            }
        }
    }
}

private val dayFormat = DateTimeFormatter.ofPattern("EEE", Locale.FRENCH)
private val dateFormat = DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH)
private val barBlue = Color(0xFF2F86EB)
private val learnedGreen = Color(0xFF2E9E2E)

/** One column per day: the answers as a bar, then the share of them that was right as a line on the same columns. */
@Composable
private fun AnswersChart(days: List<DayAnswers>) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val maxCount = days.maxOf { it.total }.coerceAtLeast(1)
    Row(Modifier.fillMaxWidth().height(90.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        days.forEach { day ->
            Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    if (day.total == 0) "" else "${day.total}",
                    fontSize = 9.sp,
                    lineHeight = 11.sp,
                    color = quiet,
                    maxLines = 1,
                    softWrap = false
                )
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                    Box(
                        Modifier
                            .fillMaxWidth(0.7f)
                            .fillMaxHeight(day.total.toFloat() / maxCount)
                            .background(barBlue, RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                    )
                }
            }
        }
    }
    DateEnds(days.first().day, days.last().day)

    val rated = days.withIndex().filter { it.value.total > 0 }
    if (rated.isEmpty()) return
    Spacer(Modifier.height(16.dp))
    ValueLine("Win rate", "${((rated.last().value.winRate ?: 0f) * 100).toInt()}%")
    Spacer(Modifier.height(6.dp))
    Curve(
        points = rated.map { (index, day) -> (index + 0.5f) / days.size to (day.winRate ?: 0f) },
        color = learnedGreen,
        bottomLabel = "0%",
        topLabel = "100%"
    )
}

@Composable
private fun MatureCurve(samples: List<MatureSample>) {
    val last = samples.lastOrNull() ?: return
    val first = samples.first()
    val span = (last.day - first.day).coerceAtLeast(1).toFloat()
    val top = samples.maxOf { it.count }.coerceAtLeast(1)
    val gained = last.count - first.count
    ValueLine("Today", if (gained > 0) "${last.count} (+$gained)" else "${last.count}")
    Spacer(Modifier.height(6.dp))
    Curve(
        points = samples.map { (if (samples.size == 1) 1f else (it.day - first.day) / span) to it.count.toFloat() / top },
        color = learnedGreen,
        bottomLabel = "0",
        topLabel = "$top"
    )
    if (samples.size > 1) DateEnds(first.day, last.day)
}

@Composable
private fun ValueLine(label: String, value: String) = Row(Modifier.fillMaxWidth()) {
    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun DateEnds(first: Long, last: Long) = Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Text(LocalDate.ofEpochDay(first).format(dateFormat), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = color)
    Text(LocalDate.ofEpochDay(last).format(dateFormat), style = MaterialTheme.typography.labelSmall, color = color)
}

/** [points] go from 0 to 1 on both axes. */
@Composable
private fun Curve(points: List<Pair<Float, Float>>, color: Color, bottomLabel: String, topLabel: String) {
    val grid = MaterialTheme.colorScheme.outlineVariant
    val labels = MaterialTheme.colorScheme.onSurfaceVariant
    Box(Modifier.fillMaxWidth().height(80.dp)) {
        Canvas(Modifier.fillMaxWidth().fillMaxHeight().padding(vertical = 4.dp)) {
            fun at(point: Pair<Float, Float>) = Offset(point.first * size.width, size.height * (1f - point.second))
            drawLine(grid, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx())
            drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
            val path = Path()
            points.map(::at).forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) }
            drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawCircle(color, 4.dp.toPx(), at(points.last()).let { it.copy(x = it.x.coerceAtMost(size.width - 4.dp.toPx())) })
        }
        Text(topLabel, Modifier.padding(top = 5.dp), style = MaterialTheme.typography.labelSmall, color = labels)
        Text(bottomLabel, Modifier.align(Alignment.BottomStart).padding(bottom = 5.dp), style = MaterialTheme.typography.labelSmall, color = labels)
    }
}

@Composable
private fun ListProgressRow(list: ListProgress) = Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(list.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            "${list.mature} / ${list.total}",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 8.dp)
        )
        Text(
            list.winRate?.let { "${(it * 100).toInt()}%" } ?: "-",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            modifier = Modifier.width(44.dp)
        )
    }
    Spacer(Modifier.height(4.dp))
    Box(
        Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(list.matureShare).background(learnedGreen))
    }
}

@Composable
private fun ForecastChart(forecast: List<Int>) {
    val maxCount = forecast.max().coerceAtLeast(1)
    val today = LocalDate.now()
    val barColor = Color(0xFF2F86EB)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(130.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        forecast.forEachIndexed { day, count ->
            val isToday = day == 0
            val textColor =
                if (isToday) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant
            val weight = if (isToday) FontWeight.SemiBold else FontWeight.Normal
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    "$count",
                    style = MaterialTheme.typography.labelSmall,
                    color = textColor,
                    fontWeight = weight,
                    maxLines = 1
                )
                Spacer(Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.6f)
                            .fillMaxHeight(count.toFloat() / maxCount)
                            .background(
                                if (isToday) barColor else barColor.copy(alpha = 0.75f),
                                RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp)
                            )
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    if (isToday) "Today" else today.plusDays(day.toLong()).format(dayFormat),
                    style = MaterialTheme.typography.labelSmall,
                    color = textColor,
                    fontWeight = weight,
                    maxLines = 1,
                    overflow = TextOverflow.Clip
                )
            }
        }
    }
}

private fun maturityColor(maturity: Maturity): Color = when (maturity) {
    Maturity.New -> Color(0xFFB0BEC5)
    Maturity.Learning -> Color(0xFFFF9900)
    Maturity.Young -> Color(0xFFFFCC00)
    Maturity.Mature -> Color(0xFF7CC63A)
    Maturity.Mastered -> Color(0xFF2E9E2E)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MaturityBar(counts: Map<Maturity, Int>) {
    val present = Maturity.entries.filter { (counts[it] ?: 0) > 0 }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(18.dp)
            .clip(RoundedCornerShape(9.dp)),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        present.forEach { stage ->
            Box(
                modifier = Modifier
                    .weight(counts.getValue(stage).toFloat())
                    .fillMaxHeight()
                    .background(maturityColor(stage))
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Maturity.entries.forEach { stage ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(10.dp)
                        .background(maturityColor(stage), CircleShape)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    stage.label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    "${counts[stage] ?: 0}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun StatSummaryItem(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
    }
}

fun scoreColor(score: Int): Color = when (score) {
    0 -> Color(0xFFFF0000)
    1 -> Color(0xFFFF3300)
    2 -> Color(0xFFFF6600)
    3 -> Color(0xFFFF9900)
    4 -> Color(0xFFFFCC00)
    5 -> Color(0xFFFFFF00)
    6 -> Color(0xFFCCFF00)
    7 -> Color(0xFF99FF00)
    8 -> Color(0xFF66FF00)
    9 -> Color(0xFF33FF00)
    else -> Color(0xFF00CC00)
}
