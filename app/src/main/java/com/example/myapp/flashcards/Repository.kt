package com.example.myapp.flashcards

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import com.example.myapp.calendar.CalendarItem
import com.example.myapp.calendar.CalendarKind
import com.example.myapp.calendar.localDate
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

class FlashcardRepository(private val context: Context) {

    private val dao = AppDatabase.get(context).flashcardDao()
    private val lotteryMutex = Mutex()

    fun observeLists(): Flow<List<FlashcardList>> = dao.observeLists()

    /**
     * The last lists and counts seen, so the lists screen's first frame is filled instead of a
     * spinner. The screen's own query replaces it a moment later with fresh due counts.
     */
    @Volatile var lastListsWithCounts: Pair<List<FlashcardList>, Map<String, Pair<Int, Int>>>? = null
        private set

    fun observeListsWithCounts(): Flow<Pair<List<FlashcardList>, Map<String, Pair<Int, Int>>>> {
        val now = System.currentTimeMillis()
        return combine(
            dao.observeLists(),
            dao.observeTotalCounts(),
            dao.observeDueCounts(now)
        ) { lists, totals, dues ->
            val totalById = totals.associate { it.listId to it.c }
            val dueById = dues.associate { it.listId to it.c }
            val counts = lists.associate { list ->
                list.id to ((totalById[list.id] ?: 0) to (dueById[list.id] ?: 0))
            }
            lists to counts
        }.onEach { lastListsWithCounts = it }
    }

    suspend fun primeListsWithCounts() {
        observeListsWithCounts().first()
        observeDueCount(System.currentTimeMillis()).first()
    }

    /** The last due total seen, so the menu's first frame shows it instead of 0 until the query lands. */
    @Volatile var lastDueCount: Int? = null
        private set

    fun observeDueCount(now: Long): Flow<Int> =
        dao.observeDueCounts(now).map { rows -> rows.sumOf { it.c } }.onEach { lastDueCount = it }

    suspend fun addList(list: FlashcardList) = placeLists(listOf(list))

    /**
     * Upserts lists keeping the place each already has. A new personal list goes under the personal
     * ones, above the builtin lists; a new builtin list goes next to its [NEW_LIST_PLACES] anchor,
     * else last, the lowest priority.
     */
    private suspend fun placeLists(incoming: List<FlashcardList>) {
        val current = dao.getLists().toMutableList()
        for (list in incoming) {
            val at = current.indexOfFirst { it.id == list.id }
            val place = NEW_LIST_PLACES[list.id]
            val anchor = place?.let { (id, _) -> current.indexOfFirst { it.id == id } } ?: -1
            when {
                at >= 0 -> current[at] = list
                isPersonalList(list.id) -> current.add(current.indexOfLast { isPersonalList(it.id) } + 1, list)
                anchor >= 0 -> current.add(if (place!!.second) anchor + 1 else anchor, list)
                else -> current.add(list)
            }
        }
        reorderLists(current)
    }

    suspend fun reorderLists(newOrder: List<FlashcardList>) {
        dao.upsertLists(newOrder.mapIndexed { index, list -> list.copy(order = index) })
    }

    suspend fun updateList(listId: String, newName: String) {
        dao.getList(listId)?.let { dao.upsertList(it.copy(name = newName)) }
    }

    suspend fun deleteList(listId: String) = dao.deleteList(listId)

    /**
     * Marks a whole list as reviewed front side only. Turning it on rewrites every card it already
     * holds; turning it off only stops applying it to the cards added next, since a card put back on
     * a random side would be a different card to learn.
     */
    suspend fun setListFixedSide(listId: String, fixedSide: Boolean) {
        val list = dao.getList(listId) ?: return
        dao.upsertList(list.copy(fixedSide = fixedSide))
        if (!fixedSide) return
        val toFix = dao.getElements(listId).filter { it.randomSide }
        if (toFix.isNotEmpty()) dao.upsertElements(toFix.map { it.copy(randomSide = false) })
    }

    fun observeElements(listId: String): Flow<List<FlashcardElement>> = dao.observeElements(listId)

    suspend fun getElements(listId: String): List<FlashcardElement> = dao.getElements(listId)

    suspend fun getListNames(): Map<String, String> = dao.getLists().associate { it.id to it.name }

    suspend fun addElement(listId: String, element: FlashcardElement) = addElements(listId, listOf(element))

    /** A card entering a fixed-side list is fixed side too, whatever it asked for. */
    suspend fun addElements(listId: String, elements: List<FlashcardElement>) {
        val fixedSide = dao.getList(listId)?.fixedSide == true
        dao.upsertElements(
            elements.map {
                val moved = it.copy(listId = listId)
                if (fixedSide) moved.copy(randomSide = false) else moved
            }
        )
    }

    suspend fun updateElement(element: FlashcardElement) = dao.upsertElement(element)

    suspend fun deleteElement(elementId: String) = dao.deleteElement(elementId)

    suspend fun getStats(listId: String? = null): FlashcardStats {
        val elements = if (listId != null) dao.getElements(listId) else dao.getAllElements()
        val now = System.currentTimeMillis()
        val today = LocalDate.now().toEpochDay()
        dao.recordReviewDay(today)
        val history = if (listId != null) dao.getReviewDays(listId) else dao.getReviewDays()
        return FlashcardStats(
            totalCards = elements.size,
            dueCards = elements.count { isDue(it, now) },
            totalWins = elements.sumOf { it.totalWins },
            totalLosses = elements.sumOf { it.totalLosses },
            maturity = elements.groupingBy { it.maturity }.eachCount(),
            forecast = dueForecast(elements, now),
            answers = dailyAnswers(history, today),
            matureCurve = matureCurve(history),
            lists = if (listId != null) emptyList() else listProgress(dao.getLists(), elements)
        )
    }

    /** Files one answer under [day], or takes it back with [undo]. The card must be stored already. */
    suspend fun recordAnswer(listId: String, won: Boolean, day: Long, undo: Boolean = false) {
        val by = if (undo) -1 else 1
        dao.recordReviewDay(day, listId, wins = if (won) by else 0, losses = if (won) 0 else by)
    }

    suspend fun backupJson(): JSONObject {
        val lists = dao.getLists()
        val cards = dao.getAllElements()
        val jsonLists = JSONArray().also { arr -> lists.forEach { arr.put(it.toJson()) } }
        val jsonCards = JSONArray().also { arr ->
            cards.forEach { card ->
                arr.put(card.toJson().also { json ->
                    context.userImageBase64(card.image)?.let { json.put("imageData", it) }
                })
            }
        }
        return JSONObject().apply {
            put("version", 1)
            put("lists", jsonLists)
            put("cards", jsonCards)
        }
    }

    suspend fun importFromJson(json: String) = upsertBundle(JSONObject(json))

    // Parses a { "lists": [...], "cards": [...] } bundle into the DB, dropping any
    // card whose list isn't part of the same bundle. A picked picture travels in the card as "imageData".
    private suspend fun upsertBundle(obj: JSONObject) {
        val lists = FlashcardList.listFromJsonString(obj.getJSONArray("lists").toString())
        val jsonCards = obj.getJSONArray("cards")
        val cards = FlashcardElement.listFromJsonString(jsonCards.toString())
        for (i in 0 until jsonCards.length()) {
            val json = jsonCards.getJSONObject(i)
            val data = json.optString("imageData")
            if (data.isNotEmpty()) context.restoreUserImage(json.optString("image"), data)
        }
        val validListIds = lists.map { it.id }.toSet()
        if (lists.isNotEmpty()) placeLists(lists)
        val validCards = cards.filter { it.listId in validListIds }
        if (validCards.isNotEmpty()) dao.upsertElements(validCards)
    }

    suspend fun resetElement(elementId: String) {
        dao.getElement(elementId)?.let { dao.upsertElement(it.resetProgress()) }
    }

    /**
     * Once a day, halves the remaining wait of one card drawn among those not due for another day,
     * weighted by that wait, so nothing sits forgotten for months. Returns the drawn card with its
     * wait before and after, or null when today's draw already happened or no card qualifies.
     */
    suspend fun dailyLottery(now: Long = System.currentTimeMillis()): DailyLottery? = lotteryMutex.withLock {
        val today = LocalDate.now().toString()
        if (context.flashcardDataStore.data.first()[lotteryDayKey] == today) return null
        context.flashcardDataStore.edit { it[lotteryDayKey] = today }
        val card = drawWeightedByWait(dao.getAllElements().filter { it.nextReviewAt - now > DAY_MS }, now)
            ?: return null
        val halved = halveRemainingWait(card, now)
        dao.upsertElement(halved)
        return DailyLottery(halved, card.nextReviewAt - now, halved.nextReviewAt - now)
    }

    /**
     * Brings the card library up to date at app start: folds the [MERGED_LISTS] into their target,
     * seeds the builtin lists this install doesn't have yet, applies the pending [RESETS], sorts the
     * lists into [DEFAULT_PRIORITY] once, drops mastered cards outside the builtin lists (interval
     * above 6 months), then the pictures no card points at any more.
     */
    suspend fun seedAndPurge() {
        mergeLists()
        val seeded = context.flashcardDataStore.data.first()[seedVersionKey] ?: 0
        if (seeded < SEEDS.last().first) {
            SEEDS.filter { (version, _) -> version > seeded }.forEach { (_, file) -> seedAssets(file) }
            renameBuiltinLists()
            context.flashcardDataStore.edit { it[seedVersionKey] = SEEDS.last().first }
        }
        val reset = context.flashcardDataStore.data.first()[resetVersionKey] ?: 0
        if (reset < RESETS.last().first) {
            val ids = RESETS.filter { (version, _) -> version > reset }.map { it.second }.toSet()
            val allShipped = SEEDS.flatMap { (_, file) -> seedCards(file) }
            val shipped = allShipped.filter { it.id in ids || it.listId in ids }
            dao.upsertElements(shipped)
            val shippedIds = allShipped.map { it.id }.toSet()
            ids.filter { it !in shippedIds && it !in builtinListIds }.forEach { dao.deleteElement(it) }
            context.flashcardDataStore.edit { it[resetVersionKey] = RESETS.last().first }
        }
        if (context.flashcardDataStore.data.first()[priorityOrderKey] != true) {
            val (personal, builtin) = dao.getLists().partition { isPersonalList(it.id) }
            reorderLists(personal + builtin.sortedBy { DEFAULT_PRIORITY.indexOf(it.id) })
            context.flashcardDataStore.edit { it[priorityOrderKey] = true }
        }
        dao.purgeMasteredCards(MASTERED_MINUTES, builtinListIds)
        context.sweepCardImages(dao.getImages())
        dao.recordReviewDay(LocalDate.now().toEpochDay())
    }

    /**
     * Keeps the Birthdays list matched to the calendar's birthdays for as long as the app runs: one
     * card per birthday, name on one side and day on the other. A birthday whose name or day changed
     * starts over, one removed from the calendar leaves the list.
     */
    suspend fun followBirthdays() {
        AppDatabase.get(context).calendarDao().observeAll()
            .map { items -> items.filter { it.kind == CalendarKind.BIRTHDAY } }
            .distinctUntilChanged()
            .collect { syncBirthdays(it) }
    }

    private suspend fun syncBirthdays(birthdays: List<CalendarItem>) {
        if (dao.getList(BIRTHDAYS_LIST_ID) == null) {
            addList(FlashcardList(id = BIRTHDAYS_LIST_ID, name = "Birthdays"))
        }
        val existing = dao.getElements(BIRTHDAYS_LIST_ID).associateBy { it.id }
        val wanted = birthdays.map { item ->
            FlashcardElement(
                id = "birthday-${item.id}",
                listId = BIRTHDAYS_LIST_ID,
                name = item.title,
                definition = item.localDate().format(birthdayFormat)
            )
        }
        val changed = wanted.filter { card ->
            val old = existing[card.id]
            old == null || old.name != card.name || old.definition != card.definition
        }
        if (changed.isNotEmpty()) dao.upsertElements(changed)
        val wantedIds = wanted.map { it.id }.toSet()
        existing.keys.filter { it !in wantedIds }.forEach { dao.deleteElement(it) }
    }

    // Moves the cards of each list in MERGED_LISTS into the one it was merged into, progress kept.
    private suspend fun mergeLists() {
        var merged = false
        for ((old, into) in MERGED_LISTS) {
            val moved = dao.getElements(old)
            if (moved.isNotEmpty()) dao.upsertElements(moved.map { it.copy(listId = into) })
            if (dao.getList(old) != null) {
                dao.deleteList(old)
                merged = true
            }
        }
        if (merged) renameBuiltinLists()
    }

    private suspend fun seedAssets(filename: String) {
        try {
            val json = context.assets.open(filename).bufferedReader().readText()
            upsertBundle(JSONObject(json))
        } catch (e: Exception) {
            Log.w("FlashcardRepository", "Failed to seed from $filename", e)
        }
    }

    private fun seedJson(filename: String): JSONObject =
        JSONObject(context.assets.open(filename).bufferedReader().readText())

    private fun seedCards(filename: String): List<FlashcardElement> =
        FlashcardElement.listFromJsonString(seedJson(filename).getJSONArray("cards").toString())

    // A seed bump also gives every builtin list its shipped name back, keeping the order it was dragged to.
    private suspend fun renameBuiltinLists() {
        val shipped = SEEDS.flatMap { (_, file) ->
            FlashcardList.listFromJsonString(seedJson(file).getJSONArray("lists").toString())
        }.associate { it.id to it.name }
        val renamed = dao.getLists().mapNotNull { list ->
            shipped[list.id]?.takeIf { it != list.name }?.let { list.copy(name = it) }
        }
        if (renamed.isNotEmpty()) dao.upsertLists(renamed)
    }

    val hidePersonal: Flow<Boolean> =
        context.flashcardDataStore.data.map { it[hidePersonalKey] == true }.distinctUntilChanged()

    suspend fun setHidePersonal(hide: Boolean) {
        context.flashcardDataStore.edit { it[hidePersonalKey] = hide }
    }

    fun observeAllElements(): Flow<List<FlashcardElement>> = dao.observeAllElements()

    /**
     * The cards Play all draws from, with each list's draw weight. The lists screen order is the
     * priority: walking down it, the lists open up to and including the first holding a card never
     * answered right (or not since a lost golden card reset it, see [FlashcardElement.needsWin]), so
     * a list dragged below that one closes and one dragged above it becomes the next to learn. A list
     * weighs 1 / (its rank among the open ones + 1). With [hidePersonal] the personal lists close
     * nothing, since the game leaves their cards out.
     */
    suspend fun getPlayAll(hidePersonal: Boolean): PlayAll {
        val byList = dao.getAllElements().groupBy { it.listId }
        val needingWin = byList.filterValues { cards -> cards.any { it.needsWin } }.keys
        val open = openListIds(dao.getLists().map { it.id }, needingWin, hidePersonal)
        return PlayAll(
            cards = open.flatMap { byList[it].orEmpty() },
            weights = open.withIndex().associate { (rank, id) -> id to 1.0 / (rank + 1) }
        )
    }

    /** The lists holding a card that needs a win, for the lists screen to grey the closed ones live. */
    fun observeListsNeedingWin(): Flow<Set<String>> = dao.observeListsNeedingWin().map { it.toSet() }

    companion object {
        /** The lists Play all opens, in [order]: see [getPlayAll]. */
        fun openListIds(order: List<String>, needingWin: Set<String>, hidePersonal: Boolean): List<String> {
            val frontier = order.indexOfFirst { it in needingWin && !(hidePersonal && isPersonalList(it)) }
            return if (frontier < 0) order else order.take(frontier + 1)
        }

        private val seedVersionKey = intPreferencesKey("seed_version")
        // Each file with the seed version that shipped it. Seeding upserts the cards, wiping their
        // progress, so a new list gets the next version and leaves the older ones alone.
        private val SEEDS = listOf(
            4 to "seed_capitals.json",
            4 to "seed_prefectures.json",
            4 to "seed_dept_numbers.json",
            5 to "seed_flags.json",
            6 to "seed_maps.json",
            6 to "seed_dept_maps.json",
            7 to "seed_region_maps.json",
            8 to "seed_arrondissement_maps.json",
            9 to "seed_state_maps.json",
            9 to "seed_state_flags.json",
            10 to "seed_prefecture_maps.json",
            10 to "seed_capital_maps.json",
            10 to "seed_state_capitals.json",
            11 to "seed_elements.json",
            12 to "seed_sea_maps.json",
            13 to "seed_transit_lines.json",
            15 to "seed_river_maps.json",
            15 to "seed_suburb_maps.json",
            15 to "seed_paris_places.json",
            15 to "seed_autoroute_maps.json",
            15 to "seed_dept_regions.json",
            16 to "seed_element_numbers.json",
            17 to "seed_satellite_cities.json"
        )
        // Where a builtin list shipped after the first sort lands in the dragged order: next to this
        // list, after it when true. Seeded in SEEDS order, so an anchor shipped alongside comes first.
        private val NEW_LIST_PLACES = mapOf(
            "builtin-river-maps-v1" to ("builtin-sea-maps-v1" to true),
            "builtin-suburb-maps-v1" to ("builtin-prefecture-maps-v1" to false),
            "builtin-paris-places-v1" to ("builtin-capital-maps-v1" to true),
            "builtin-autoroute-maps-v1" to ("builtin-elements-v1" to false),
            "builtin-dept-regions-v1" to ("builtin-autoroute-maps-v1" to true),
            "builtin-element-numbers-v1" to ("builtin-elements-v1" to true),
            "builtin-satellite-cities-v1" to ("builtin-capital-maps-v1" to true)
        )
        private val hidePersonalKey = booleanPreferencesKey("hide_personal")
        // Set once the lists were sorted into DEFAULT_PRIORITY; from then on the dragged order rules.
        private val priorityOrderKey = booleanPreferencesKey("priority_order_v1")
        // The builtin lists from the most to the least worth learning, the order they are first sorted in.
        private val DEFAULT_PRIORITY = listOf(
            "builtin-capitals-v1",
            "builtin-flags-v1",
            "builtin-maps-v1",
            "builtin-dept-maps-v1",
            "builtin-prefectures-v1",
            "builtin-region-maps-v1",
            "builtin-arrondissement-maps-v1",
            "builtin-transit-lines-v1",
            "builtin-sea-maps-v1",
            "builtin-river-maps-v1",
            "builtin-suburb-maps-v1",
            "builtin-prefecture-maps-v1",
            "builtin-dept-numbers-v1",
            "builtin-state-maps-v1",
            "builtin-state-capitals-v1",
            "builtin-capital-maps-v1",
            "builtin-satellite-cities-v1",
            "builtin-paris-places-v1",
            "builtin-state-flags-v1",
            "builtin-autoroute-maps-v1",
            "builtin-dept-regions-v1",
            "builtin-elements-v1",
            "builtin-element-numbers-v1"
        )
        // Lists merged into another, so a list's name never tells which kind of city a card shows.
        private val MERGED_LISTS = listOf(
            "builtin-cities-world-v1" to "builtin-capital-maps-v1",
            "builtin-state-capital-maps-v1" to "builtin-capital-maps-v1",
            "builtin-cities-fr-v1" to "builtin-prefecture-maps-v1"
        )
        private val lotteryDayKey = stringPreferencesKey("lottery_day")
        private const val DAY_MS = 24 * 60 * 60_000L
        private val resetVersionKey = intPreferencesKey("reset_version")
        // Builtin cards whose text or picture was edited, with the version that shipped the edit:
        // they are replaced once by their shipped version, which also wipes their progress since
        // they may have been learned from the old one. A card added to an already seeded list is
        // listed here too, which inserts it. A list id stands for all its cards. Entries of a version
        // the phone already applied are dropped.
        private val RESETS = listOf(
            7 to "flag-sv",
            7 to "flag-ni",
            7 to "flag-py",
            7 to "flag-yt",
            7 to "flag-gu",
            8 to "builtin-maps-v1",
            8 to "deptmap-971",
            8 to "deptmap-972",
            8 to "deptmap-973",
            8 to "deptmap-974",
            8 to "deptmap-976",
            8 to "regionmap-01",
            8 to "regionmap-02",
            8 to "regionmap-03",
            8 to "regionmap-04",
            8 to "regionmap-06",
            9 to "map-bq",
            9 to "map-ck",
            9 to "map-fm",
            9 to "map-gs",
            9 to "map-ki",
            9 to "map-mh",
            9 to "map-mp",
            9 to "map-mu",
            9 to "map-pf",
            9 to "map-pn",
            9 to "map-sb",
            9 to "map-sc",
            9 to "map-sh",
            9 to "map-tf",
            9 to "map-tk",
            9 to "map-tv"
        ) + listOf(
            // Smaller island specks, and arrondissements drawn without the lines between the others.
            "map-ad", "map-ai", "map-aq", "map-ag", "map-aw", "map-au", "map-bs", "map-bb", "map-bm",
            "map-bq", "map-br", "map-cv", "map-cl", "map-co", "map-km", "map-kr", "map-cr", "map-dk",
            "map-es", "map-fj", "map-gi", "map-gd", "map-gu", "map-gg", "map-gq", "map-gs", "map-hn",
            "map-hk", "map-id", "map-it", "map-jp", "map-je", "map-ki", "map-li", "map-mo", "map-mv",
            "map-mt", "map-mu", "map-yt", "map-fm", "map-mc", "map-ms", "map-nr", "map-nu", "map-nc",
            "map-nz", "map-pw", "map-pg", "map-ph", "map-pf", "map-pr", "map-pt", "map-gb", "map-re",
            "map-bl", "map-kn", "map-sm", "map-sx", "map-pm", "map-vc", "map-sh", "map-ws", "map-as",
            "map-sc", "map-sg", "map-st", "map-tw", "map-tf", "map-io", "map-tk", "map-to", "map-tv",
            "map-vu", "map-va", "map-ve", "map-wf", "map-ax", "map-us", "map-cx", "map-nf", "map-im",
            "map-ky", "map-cc", "map-ck", "map-mp", "map-mh", "map-pn", "map-sb", "map-tc", "map-vg",
            "builtin-arrondissement-maps-v1", "statemap-ak", "statemap-hi",
            // The overseas places already asked in Pays (carte), deleted from these two lists.
            "deptmap-971", "deptmap-972", "deptmap-973", "deptmap-974", "deptmap-976",
            "regionmap-01", "regionmap-02", "regionmap-03", "regionmap-04", "regionmap-06"
        ).map { 10 to it } + listOf(
            // The capitals and world cities drawn with a lens, and the places shifted to the middle of their page.
            "builtin-capital-maps-v1", "builtin-cities-world-v1",
            "map-af", "map-al", "map-aq", "map-au", "map-bb", "map-bg", "map-bm", "map-bz", "map-cc",
            "map-co", "map-cv", "map-cx", "map-dj", "map-dz", "map-ec", "map-eg", "map-eh", "map-er",
            "map-es", "map-fi", "map-fk", "map-gd", "map-gf", "map-gi", "map-gl", "map-gm", "map-gn",
            "map-gr", "map-gt", "map-gu", "map-gw", "map-gy", "map-is", "map-jp", "map-kg", "map-km",
            "map-kp", "map-kz", "map-lc", "map-lr", "map-ls", "map-ma", "map-md", "map-me", "map-mg",
            "map-mk", "map-ml", "map-mm", "map-mn", "map-mp", "map-mq", "map-mr", "map-mt", "map-mu",
            "map-mv", "map-mx", "map-nz", "map-pg", "map-pk", "map-pm", "map-pn", "map-pt", "map-pw",
            "map-re", "map-ro", "map-ru", "map-sc", "map-sh", "map-sl", "map-sn", "map-so", "map-sr",
            "map-sv", "map-sz", "map-tf", "map-tj", "map-tl", "map-tn", "map-tt", "map-ua", "map-vc",
            "map-ve", "map-xk", "map-ye", "map-yt", "map-za",
            "prefmap-972", "prefmap-973", "prefmap-974", "prefmap-976",
            "statemap-ak", "statemap-hi", "uscapmap-ak", "uscapmap-hi"
        ).map { 12 to it } + listOf(
            // The capitals drawn with their borders again, the tiny countries' ones deleted.
            "ae", "af", "al", "am", "ao", "ar", "at", "au", "az", "ba", "bd", "be", "bf", "bg", "bi", "bj",
            "bn", "bo", "br", "bs", "bt", "bw", "by", "bz", "ca", "cd", "cf", "cg", "ch", "ci", "cl", "cm",
            "cn", "co", "cr", "cu", "cv", "cy", "cz", "de", "dj", "dk", "do", "dz", "ec", "ee", "eg", "er",
            "es", "et", "fi", "fj", "fm", "fr", "ga", "gb", "ge", "gh", "gm", "gn", "gq", "gr", "gt", "gw",
            "gy", "hn", "hr", "ht", "hu", "id", "ie", "il", "in", "iq", "ir", "is", "it", "jm", "jo", "jp",
            "ke", "kg", "kh", "ki", "km", "kp", "kr", "kw", "kz", "la", "lb", "lk", "lr", "ls", "lt", "lv",
            "ly", "ma", "md", "me", "mg", "mh", "mk", "ml", "mm", "mn", "mr", "mu", "mv", "mw", "mx", "my",
            "mz", "na", "ne", "ng", "ni", "nl", "no", "np", "nz", "om", "pa", "pe", "pg", "ph", "pk", "pl",
            "ps", "pt", "pw", "py", "qa", "ro", "rs", "ru", "rw", "sa", "sb", "sc", "sd", "se", "si", "sk",
            "sl", "sn", "so", "sr", "ss", "st", "sv", "sy", "sz", "td", "tg", "th", "tj", "tl", "tm", "tn",
            "to", "tr", "tt", "tv", "tw", "tz", "ua", "ug", "us", "uy", "uz", "ve", "vn", "vu", "ws", "xk",
            "ye", "za", "zm", "zw", "ad", "ag", "bb", "bh", "dm", "gd", "kn", "lc", "li", "lu", "mc", "mt",
            "nr", "sg", "sm", "va", "vc"
        ).map { 13 to "capmap-$it" } + listOf(
            // The big cities added to the merged list.
            "1159133777", "1159135709", "1159139051", "1159139461", "1159140545", "1159146875",
            "1159146905", "1159146949", "1159147717", "1159148063", "1159148253", "1159149323",
            "1159149333", "1159149351", "1159149365", "1159149367", "1159149371", "1159149407",
            "1159149435", "1159149707", "1159149967", "1159150127", "1159150193", "1159150303",
            "1159150569", "1159150591", "1159150611", "1159150643", "1159150669", "1159150701",
            "1159150705", "1159150719", "1159150721", "1159150751", "1159150805", "1159150857",
            "1159150903", "1159150953", "1159150971", "1159151035", "1159151065", "1159151093",
            "1159151133", "1159151135", "1159151137", "1159151141", "1159151165", "1159151169",
            "1159151215", "1159151227", "1159151235", "1159151237", "1159151279", "1159151285",
            "1159151297", "1159151305", "1159151327", "1159151339", "1159151345", "1159151363",
            "1159151367", "1159151389", "1159151397", "1159151399", "1159151407", "1159151417",
            "1159151421", "1159151433", "1159151447", "1159151451", "1159151461", "1159151473",
            "1159151477"
        ).map { 13 to "citywmap-$it" } + listOf(
            // The seas and gulfs drawn zoomed out, with the continents around them.
            "adriatic-sea", "aegean-sea", "amundsen-sea", "andaman-sea", "arabian-sea", "arafura-sea",
            "baffin-bay", "balearic-sea", "baltic-sea", "banda-sea", "barents-sea", "bay-of-bengal",
            "bay-of-biscay", "beaufort-sea", "bellingshausen-sea", "bering-sea", "bismarck-sea", "black-sea",
            "bo-hai", "caribbean-sea", "caspian-sea", "celebes-sea", "ceram-sea", "chukchi-sea", "coral-sea",
            "east-china-sea", "english-channel", "greenland-sea", "gulf-of-aden", "gulf-of-alaska",
            "gulf-of-bothnia", "gulf-of-guinea", "gulf-of-mexico", "gulf-of-thailand", "hudson-bay",
            "ionian-sea", "irish-sea", "java-sea", "kara-sea", "labrador-sea", "laccadive-sea", "laptev-sea",
            "mediterranean-sea", "molucca-sea", "mozambique-channel", "north-sea", "norwegian-sea",
            "persian-gulf", "philippine-sea", "red-sea", "ross-sea", "scotia-sea", "sea-of-japan",
            "sea-of-okhotsk", "solomon-sea", "south-china-sea", "sulu-sea", "tasman-sea", "timor-sea",
            "tyrrhenian-sea", "weddell-sea", "white-sea", "yellow-sea"
        ).map { 14 to "seamap-$it" } + listOf(
            // The polar seas shown on the whole Arctic or Antarctic map, the Scotia Sea drawn whole.
            "amundsen-sea", "barents-sea", "beaufort-sea", "bellingshausen-sea", "chukchi-sea",
            "greenland-sea", "kara-sea", "laptev-sea", "norwegian-sea", "ross-sea", "scotia-sea",
            "weddell-sea", "white-sea", "baffin-bay"
        ).map { 15 to "seamap-$it" } + listOf(
            // The Bering Sea and the seas around China drawn wider.
            "bering-sea", "bo-hai", "yellow-sea", "east-china-sea", "south-china-sea"
        ).map { 16 to "seamap-$it" } + listOf(
            // Every sea at the same zoom, centered on itself, the tiny ones with a lens of one span.
            "adriatic-sea", "aegean-sea", "amundsen-sea", "andaman-sea", "arabian-sea", "arafura-sea",
            "arctique", "austral", "baffin-bay", "balearic-sea", "baltic-sea", "banda-sea", "barents-sea",
            "bay-of-bengal", "bay-of-biscay", "beaufort-sea", "bellingshausen-sea", "bering-sea",
            "bismarck-sea", "black-sea", "bo-hai", "caribbean-sea", "caspian-sea", "celebes-sea",
            "ceram-sea", "chukchi-sea", "coral-sea", "east-china-sea", "english-channel", "greenland-sea",
            "gulf-of-aden", "gulf-of-alaska", "gulf-of-bothnia", "gulf-of-guinea", "gulf-of-mexico",
            "gulf-of-thailand", "hudson-bay", "ionian-sea", "irish-sea", "java-sea", "kara-sea",
            "labrador-sea", "laccadive-sea", "laptev-sea", "mediterranean-sea", "molucca-sea",
            "mozambique-channel", "north-sea", "norwegian-sea", "persian-gulf", "philippine-sea",
            "red-sea", "ross-sea", "scotia-sea", "sea-of-japan", "sea-of-okhotsk", "solomon-sea",
            "south-china-sea", "sulu-sea", "tasman-sea", "timor-sea", "tyrrhenian-sea", "weddell-sea",
            "white-sea", "yellow-sea"
        ).map { 17 to "seamap-$it" } + listOf(
            // Every transit line on the same map of all of them, with the same Paris zoom.
            17 to "builtin-transit-lines-v1"
        ) + listOf(
            // The seas of Antarctica all on the Océan Austral map, no lens.
            "amundsen-sea", "bellingshausen-sea", "ross-sea", "scotia-sea", "weddell-sea"
        ).map { 18 to "seamap-$it" } + listOf(
            // A thinner red line, on a map zoomed closer to Paris.
            18 to "builtin-transit-lines-v1"
        ) + listOf(
            // The elements split in two: the symbol here, the atomic number in a list of its own.
            19 to "builtin-elements-v1"
        ) + listOf(
            // Smaller city dots, so cities close to each other read apart.
            "builtin-capital-maps-v1", "builtin-prefecture-maps-v1", "builtin-paris-places-v1"
        ).map { 20 to it } + listOf(
            // "(R)" after each department, so it never reads as the department number list.
            21 to "builtin-dept-regions-v1"
        ) + listOf(
            // The straits and the gulfs added to the seas.
            "bab-el-mandeb", "bering-strait", "bosporus", "dardanelles", "drake-passage",
            "estrecho-de-magellanes", "golfo-de-california", "gulf-of-carpentaria", "gulf-of-finland",
            "gulf-of-oman", "gulf-of-saint-lawrence", "gulf-of-tonkin", "korea-strait",
            "strait-of-gibraltar", "strait-of-hormuz", "strait-of-malacca", "straits-of-florida",
            "taiwan-strait"
        ).map { 22 to "seamap-$it" } + listOf(
            // The narrowest straits zoomed out to the other straits' lens.
            "bosporus", "dardanelles", "strait-of-gibraltar"
        ).map { 23 to "seamap-$it" }
        private const val BIRTHDAYS_LIST_ID = "builtin-birthdays-v1"
        private val birthdayFormat = DateTimeFormatter.ofPattern("d MMMM", Locale.FRENCH)
        private val builtinListIds = DEFAULT_PRIORITY + BIRTHDAYS_LIST_ID

        /** A list the header's eye hides when someone plays along: Birthdays and every list made by hand. */
        fun isPersonalList(listId: String): Boolean =
            listId == BIRTHDAYS_LIST_ID || listId !in builtinListIds
    }
}

data class PlayAll(val cards: List<FlashcardElement>, val weights: Map<String, Double>)

data class DailyLottery(val card: FlashcardElement, val waitBeforeMs: Long, val waitAfterMs: Long)

val Context.flashcardDataStore by preferencesDataStore("flashcards")
