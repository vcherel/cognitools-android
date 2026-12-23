package com.example.myapp.journal

import org.json.JSONArray
import org.json.JSONObject

// The shapes below mirror `src/daily_journal/issue.py` in ~/Documents/Code/daily-journal, which
// writes the issues and reads the feedback: a field changed here must change there.

data class JournalSource(val name: String, val url: String)

/** The item's A/B test: a version B of it trying one idea, which [test] names (kept from the reader).
 *  The laptop fills in every field B left out from the item, so B is shown as it is. */
data class JournalAlt(
    val test: String,
    val title: String,
    val summary: String,
    val body: String,
    val meta: String = "",
    val image: String = "",
    val imageCaption: String = "",
    val video: String = "",
    val map: String = "",
    val diagram: String = "",
    val tables: List<String> = emptyList()
)

data class JournalItem(
    val id: String,
    val title: String,
    val summary: String,
    val body: String,
    val meta: String,
    /** Set on events and exhibitions: the line the Todo list gets, blank to build it from the title and meta. */
    val todoLine: String,
    /** Set on the exploration and Sujets à l'essai items: the subject being tried. */
    val subject: String,
    /** An https picture URL, blank when the item has none. */
    val image: String,
    /** What [image] shows and adds to the item, shown under it. */
    val imageCaption: String,
    /** An https video file URL (a Tendances & shitposts post), streamed when played, blank when the item has none. */
    val video: String = "",
    /** A locator map the laptop drew for the item, as a PNG data URI, blank when it has none. */
    val map: String = "",
    /** A schema the laptop drew for the item, as a PNG data URI, blank when it has none. */
    val diagram: String,
    /** The body's tables the laptop drew, as PNG data URIs, each placed by a `[table N]` line of [body]. */
    val tables: List<String>,
    /** Set on security items: what the laptop's `/journal` skill offers to check, not shown here. */
    val check: String,
    val sources: List<JournalSource>,
    val alt: JournalAlt? = null
)

enum class SectionKind { FIXED, EXPLORE }

data class JournalSection(val id: String, val title: String, val kind: SectionKind, val items: List<JournalItem>)

data class JournalIdea(val id: String, val text: String, val reason: String)

/** One day's issue, [date] as yyyy-MM-dd, which is also what names its files. */
data class JournalIssue(
    val date: String,
    val headline: String,
    val sections: List<JournalSection>,
    val ideas: List<JournalIdea>
)

enum class IdeaAnswer(val code: String) { ACCEPTED("accepted"), DECLINED("declined") }

/** What was done with one issue: the laptop learns from it at its next run. */
data class JournalFeedback(
    /** Item id to 1 (liked) or -1 (disliked); absent means not rated. */
    val ratings: Map<String, Int> = emptyMap(),
    val notes: Map<String, String> = emptyMap(),
    val ideas: Map<String, IdeaAnswer> = emptyMap(),
    val ideaNotes: Map<String, String> = emptyMap(),
    /** Items with a source opened, a signal of interest even unrated. */
    val opened: Set<String> = emptySet(),
    /** Items added to the Todo list, the strongest signal of interest. */
    val todo: Set<String> = emptySet(),
    /** Item id to the version of its A/B test the reader preferred, "a" or "b". */
    val ab: Map<String, String> = emptyMap(),
    val general: String = ""
)

/** Where an issue was left: the first visible row of its list with its offset. */
data class JournalPosition(val index: Int = 0, val offset: Int = 0)

/** The positions per date plus the date of the issue shown last, what reopening the screen starts from. */
data class JournalPositions(val last: String? = null, val byDate: Map<String, JournalPosition> = emptyMap())

fun JournalPositions.toJson(): String = JSONObject().apply {
    last?.let { put("last", it) }
    put("issues", JSONObject().apply {
        byDate.forEach { (date, p) ->
            put(date, JSONObject().apply {
                put("index", p.index)
                put("offset", p.offset)
            })
        }
    })
}.toString()

fun parsePositions(raw: String): JournalPositions {
    val obj = JSONObject(raw)
    val issues = obj.optJSONObject("issues") ?: JSONObject()
    return JournalPositions(
        last = obj.optString("last").ifBlank { null },
        byDate = issues.keys().asSequence().associateWith { date ->
            val p = issues.getJSONObject(date)
            JournalPosition(p.optInt("index"), p.optInt("offset"))
        }
    )
}

private val DIGIT_GROUPS = Regex("""(?<![\d.,])\d{1,3}(?: \d{3})+(?!\d)""")

/** [text] with the spaces inside a number like `5 052` made non breaking, so it never splits over two lines. */
fun keepDigitGroups(text: String): String = DIGIT_GROUPS.replace(text) { it.value.replace(' ', ' ') }

private fun JSONObject.text(key: String): String = keepDigitGroups(optString(key))

fun parseIssue(raw: String): JournalIssue {
    val obj = JSONObject(raw)
    return JournalIssue(
        date = obj.getString("date"),
        headline = obj.text("headline"),
        sections = obj.getJSONArray("sections").objects().map { section ->
            JournalSection(
                id = section.getString("id"),
                title = section.getString("title"),
                kind = if (section.optString("kind") == "explore") SectionKind.EXPLORE else SectionKind.FIXED,
                items = section.getJSONArray("items").objects().map { item ->
                    JournalItem(
                        id = item.getString("id"),
                        title = keepDigitGroups(item.getString("title")),
                        summary = item.text("summary"),
                        body = item.text("body"),
                        meta = item.text("meta"),
                        todoLine = item.optString("todo_line"),
                        subject = item.optString("subject"),
                        image = item.optString("image"),
                        imageCaption = item.text("image_caption"),
                        video = item.optString("video"),
                        map = item.optString("map"),
                        diagram = item.optString("diagram"),
                        tables = item.optJSONArray("tables").stringList(),
                        check = item.optString("check"),
                        sources = item.getJSONArray("sources").objects().map {
                            JournalSource(it.optString("name"), it.getString("url"))
                        },
                        alt = item.optJSONObject("alt")?.let {
                            JournalAlt(
                                test = it.optString("test"),
                                title = keepDigitGroups(it.optString("title").ifBlank { item.getString("title") }),
                                summary = it.text("summary"),
                                body = it.text("body"),
                                meta = it.text("meta"),
                                image = it.optString("image"),
                                imageCaption = it.text("image_caption"),
                                video = it.optString("video"),
                                map = it.optString("map"),
                                diagram = it.optString("diagram"),
                                tables = it.optJSONArray("tables").stringList()
                            )
                        }
                    )
                }
            )
        },
        ideas = (obj.optJSONArray("ideas") ?: JSONArray()).objects().map {
            JournalIdea(it.getString("id"), keepDigitGroups(it.getString("text")), it.text("reason"))
        }
    )
}

fun JournalFeedback.toJson(date: String): String = JSONObject().apply {
    put("date", date)
    put("items", JSONObject().apply {
        (ratings.keys + notes.keys).forEach { id ->
            put(id, JSONObject().apply {
                put("rating", ratings[id] ?: 0)
                notes[id]?.takeIf { it.isNotBlank() }?.let { put("note", it) }
            })
        }
    })
    put("ideas", JSONObject().apply { ideas.forEach { (id, answer) -> put(id, answer.code) } })
    put("idea_notes", JSONObject().apply { ideaNotes.forEach { (id, note) -> put(id, note) } })
    put("opened", JSONArray(opened.toList()))
    put("todo", JSONArray(todo.toList()))
    put("ab", JSONObject(ab))
    put("general", general)
}.toString()

fun parseFeedback(raw: String): JournalFeedback {
    val obj = JSONObject(raw)
    val items = obj.optJSONObject("items") ?: JSONObject()
    val entries = items.keys().asSequence().map { it to items.getJSONObject(it) }.toList()
    val ideas = obj.optJSONObject("ideas") ?: JSONObject()
    val ideaNotes = obj.optJSONObject("idea_notes") ?: JSONObject()
    val ab = obj.optJSONObject("ab") ?: JSONObject()
    return JournalFeedback(
        ratings = entries.mapNotNull { (id, e) -> e.optInt("rating").takeIf { it != 0 }?.let { id to it } }.toMap(),
        notes = entries.mapNotNull { (id, e) -> e.optString("note").takeIf { it.isNotBlank() }?.let { id to it } }.toMap(),
        ideas = ideas.keys().asSequence().mapNotNull { id ->
            IdeaAnswer.entries.firstOrNull { it.code == ideas.getString(id) }?.let { id to it }
        }.toMap(),
        ideaNotes = ideaNotes.keys().asSequence().associateWith(ideaNotes::getString).filterValues { it.isNotBlank() },
        opened = (obj.optJSONArray("opened") ?: JSONArray()).strings(),
        todo = (obj.optJSONArray("todo") ?: JSONArray()).strings(),
        ab = ab.keys().asSequence().associateWith(ab::getString),
        general = obj.optString("general")
    )
}

sealed interface BodyBlock {
    data class Text(val text: String) : BodyBlock
    data class Picture(val uri: String, val caption: String = "") : BodyBlock
    data class Video(val url: String) : BodyBlock
    /** A Markdown table the laptop left as text, header row first. */
    data class Table(val rows: List<List<String>>) : BodyBlock
    /** A post quoted as `> ` lines, with the `— author · count` line after it split into its two parts. */
    data class Quote(val text: String, val author: String = "", val count: String = "") : BodyBlock
}

private val ATTRIBUTION = Regex("""^[—–]\s*(.+?)(?:\s+·\s+(.+))?$""")

private val VISUAL_MARK = Regex("""^\[(\w+)]$""")
private val TABLE_MARK = Regex("""^\[table (\d+)]$""")
private val TABLE_SEPARATOR = Regex("""^\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?$""")

private fun tableCells(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.replace("**", "").replace("`", "").trim() }

/** The item's picture, video, map and diagram by the name of the body line that places each (`[map]`). */
fun JournalItem.visuals(): Map<String, BodyBlock> = buildMap {
    if (image.isNotBlank()) put("image", BodyBlock.Picture(image, imageCaption))
    if (video.isNotBlank()) put("video", BodyBlock.Video(video))
    if (map.isNotBlank()) put("map", BodyBlock.Picture(map))
    if (diagram.isNotBlank()) put("diagram", BodyBlock.Picture(diagram))
}

/** The body cut into text, the [visuals] at the lines naming them (any never placed at the top), the
 *  drawn tables at their `[table N]` lines (any never placed at the end), the Markdown tables left as
 *  text and the quoted posts with their attribution. */
fun bodyBlocks(body: String, tables: List<String>, visuals: Map<String, BodyBlock> = emptyMap()): List<BodyBlock> {
    val lines = body.lines()
    val blocks = mutableListOf<BodyBlock>()
    val text = mutableListOf<String>()
    val placed = mutableSetOf<Int>()
    val unplaced = visuals.toMutableMap()
    fun flush() {
        text.joinToString("\n").trim('\n').takeIf { it.isNotBlank() }?.let { blocks += BodyBlock.Text(it) }
        text.clear()
    }
    var i = 0
    while (i < lines.size) {
        val line = lines[i].trim()
        val mark = TABLE_MARK.matchEntire(line)?.groupValues?.get(1)?.toInt()?.minus(1)
        val visual = VISUAL_MARK.matchEntire(line)?.groupValues?.get(1)?.let(unplaced::remove)
        if (visual != null) {
            flush()
            blocks += visual
            i++
        } else if (mark != null && mark in tables.indices) {
            flush()
            blocks += BodyBlock.Picture(tables[mark])
            placed += mark
            i++
        } else if (line.startsWith("|") && i + 1 < lines.size && TABLE_SEPARATOR.matches(lines[i + 1].trim())) {
            flush()
            var end = i + 2
            while (end < lines.size && lines[end].trim().startsWith("|")) end++
            blocks += BodyBlock.Table(listOf(tableCells(line)) + (i + 2 until end).map { tableCells(lines[it]) })
            i = end
        } else if (line.startsWith(">")) {
            flush()
            val quoted = mutableListOf<String>()
            while (i < lines.size && lines[i].trim().startsWith(">")) quoted += lines[i++].trim().removePrefix(">").trim()
            var next = i
            while (next < lines.size && lines[next].isBlank()) next++
            val attribution = lines.getOrNull(next)?.trim()?.let(ATTRIBUTION::matchEntire)
            if (attribution != null) i = next + 1
            blocks += BodyBlock.Quote(
                quoted.joinToString("\n").trim('\n'),
                attribution?.groupValues?.get(1).orEmpty(),
                attribution?.groupValues?.get(2).orEmpty()
            )
        } else {
            text += lines[i]
            i++
        }
    }
    flush()
    tables.indices.filter { it !in placed }.forEach { blocks += BodyBlock.Picture(tables[it]) }
    return unplaced.values + blocks
}

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map(::getJSONObject)

private fun JSONArray?.stringList(): List<String> = this?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()

private fun JSONArray.strings(): Set<String> = (0 until length()).map(::getString).toSet()
