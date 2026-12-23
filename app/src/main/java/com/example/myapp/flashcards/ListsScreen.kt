package com.example.myapp.flashcards

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import com.example.myapp.rememberHeldPressed
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.BackHandler
import androidx.navigation.NavController
import com.example.myapp.BackIconButton
import com.example.myapp.flashcardRepository
import com.example.myapp.formatDuration
import com.example.myapp.BottomFadeOverlay
import com.example.myapp.MyButton
import com.example.myapp.ToolChip
import com.example.myapp.ShowAlertDialog
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

// An open name prompt: what it is titled, the name it starts with, and what to do with it.
private data class NamePrompt(val title: String, val initialValue: String, val onConfirm: (String) -> Unit)

@Composable
fun FlashcardListsScreen(navController: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repository = context.flashcardRepository

    var namePrompt by remember { mutableStateOf<NamePrompt?>(null) }
    var showBulkImportDialog by remember { mutableStateOf(false) }
    var bulkImportText by remember { mutableStateOf("") }
    var selectedListId by remember { mutableStateOf("") }
    var showGlobalStats by remember { mutableStateOf(false) }

    var listsWithCountsState by remember {
        mutableStateOf(repository.lastListsWithCounts ?: Pair(emptyList<FlashcardList>(), emptyMap<String, Pair<Int, Int>>()))
    }
    var hasLoaded by remember { mutableStateOf(repository.lastListsWithCounts != null) }

    LaunchedEffect(repository) {
        repository.observeListsWithCounts().collect { pair ->
            listsWithCountsState = pair
            hasLoaded = true
        }
    }
    DailyLotteryEffect()
    val lists = listsWithCountsState.first
    val countsMap = listsWithCountsState.second

    // Local mirror of the list order so drag feels instant. Synced from the DB flow
    // while not dragging, and written back to the DB when a drag ends.
    var localLists by remember { mutableStateOf(lists) }
    val lazyListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        localLists = localLists.toMutableList().apply { add(to.index, removeAt(from.index)) }
    }
    LaunchedEffect(lists) {
        if (!reorderableState.isAnyItemDragging) localLists = lists
    }
    val needingWin by remember(repository) { repository.observeListsNeedingWin() }.collectAsState(initial = null)
    val hidePersonal by repository.hidePersonal.collectAsState(initial = null)
    // Follows the dragged order live, so a list dropped past the frontier greys at once
    val openIds = remember(localLists, needingWin, hidePersonal) {
        val needing = needingWin ?: return@remember null
        val hide = hidePersonal ?: return@remember null
        FlashcardRepository.openListIds(localLists.map { it.id }, needing, hide).toSet()
    }
    var wasDragging by remember { mutableStateOf(false) }
    LaunchedEffect(reorderableState.isAnyItemDragging) {
        val dragging = reorderableState.isAnyItemDragging
        if (wasDragging && !dragging) {
            repository.reorderLists(localLists)
        }
        wasDragging = dragging
    }

    // Back from the lists screen always lands on the app menu, whatever the stack contains
    val backToMenu: () -> Unit = { navController.popBackStack("menu", inclusive = false) }
    BackHandler { backToMenu() }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
        ) {
            Spacer(Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    BackIconButton(onBack = { backToMenu() }, modifier = Modifier.size(36.dp))
                    ToolChip(size = 32.dp)
                    Text(
                        "Lists",
                        style = MaterialTheme.typography.headlineSmall,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .padding(start = 8.dp, end = 4.dp)
                            .clickable { showGlobalStats = true }
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { navController.navigate("elements/all") },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(Icons.Default.Search, contentDescription = "Search everything")
                    }

                    IconButton(
                        onClick = { navController.navigate("game/all") },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "Play all")
                    }

                    Spacer(Modifier.width(6.dp))

                    Box(
                        modifier = Modifier
                            .height(24.dp)
                            .width(1.dp)
                            .background(Color.Gray)
                    )

                    Spacer(Modifier.width(12.dp))

                    Text(
                        "${countsMap.values.sumOf { it.second }} to review",
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        modifier = Modifier.clickable {
                            scope.launch {
                                val elements = repository.observeAllElements().first()
                                val message = waitToastText(elements, System.currentTimeMillis())
                                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                when {
                    !hasLoaded -> {
                        CircularProgressIndicator()
                    }
                    lists.isEmpty() -> {
                        Text("No lists yet", style = MaterialTheme.typography.bodyMedium)
                    }
                    else -> {
                        Box(modifier = Modifier.fillMaxSize()) {
                            LazyColumn(
                                state = lazyListState,
                                contentPadding = PaddingValues(bottom = 116.dp)
                            ) {
                                items(items = localLists, key = { it.id }) { flashcardList ->
                                    ReorderableItem(reorderableState, key = flashcardList.id) { isDragging ->
                                        FlashcardListItem(
                                            flashcardList = flashcardList,
                                            totalCount = countsMap[flashcardList.id]?.first ?: 0,
                                            dueCount = countsMap[flashcardList.id]?.second ?: 0,
                                            isDragging = isDragging,
                                            isLocked = openIds != null && flashcardList.id !in openIds,
                                            dragModifier = Modifier.longPressDraggableHandle(),
                                            onNavigate = {
                                                navController.navigate("elements/${flashcardList.id}")
                                            },
                                            onBulkImport = {
                                                selectedListId = flashcardList.id
                                                showBulkImportDialog = true
                                                bulkImportText = ""
                                            },
                                            onRename = {
                                                namePrompt = NamePrompt(
                                                    title = "Rename the list",
                                                    initialValue = flashcardList.name
                                                ) { newName ->
                                                    scope.launch { repository.updateList(flashcardList.id, newName) }
                                                }
                                            },
                                            onDelete = {
                                                scope.launch {
                                                    repository.deleteList(flashcardList.id)
                                                }
                                            },
                                            onPlay = { navController.navigate("game/${flashcardList.id}") }
                                        )
                                    }
                                }
                            }

                            BottomFadeOverlay()
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.Bottom
        ) {
            MyButton(
                text = "Create a new list",
                modifier = Modifier.fillMaxWidth().height(100.dp),
                onClick = {
                    namePrompt = NamePrompt(title = "New list", initialValue = "") { newName ->
                        scope.launch { repository.addList(FlashcardList(name = newName)) }
                    }
                }
            )
        }
    }

    if (showBulkImportDialog) {
        BulkImportDialog(
            bulkImportText = bulkImportText,
            onTextChange = { bulkImportText = it },
            onDismiss = { showBulkImportDialog = false },
            onConfirm = {
                if (bulkImportText.isNotBlank()) {
                    val newElements = parseBulkImportLines(bulkImportText, selectedListId)

                    if (newElements.isNotEmpty()) {
                        scope.launch {
                            repository.addElements(selectedListId, newElements)
                            Toast.makeText(
                                context,
                                "${newElements.size} card(s) added",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    showBulkImportDialog = false
                }
            }
        )
    }

    namePrompt?.let { prompt ->
        var promptText by remember(prompt) {
            mutableStateOf(TextFieldValue(prompt.initialValue, selection = TextRange(0, prompt.initialValue.length)))
        }
        val focusRequester = remember(prompt) { FocusRequester() }
        ShowAlertDialog(
            onDismiss = { namePrompt = null },
            title = prompt.title,
            textContent = {
                TextField(
                    value = promptText,
                    onValueChange = { promptText = it },
                    label = { Text("List name") },
                    modifier = Modifier.focusRequester(focusRequester)
                )
                LaunchedEffect(Unit) { focusRequester.requestFocus() }
            },
            onCancel = { namePrompt = null },
            onConfirm = {
                if (promptText.text.isNotBlank()) {
                    prompt.onConfirm(promptText.text)
                    namePrompt = null
                }
            }
        )
    }

    if (showGlobalStats) {
        StatsSheet(
            title = "All lists",
            onDismiss = { showGlobalStats = false },
            loadStats = { repository.getStats() }
        )
    }
}

// Each line is "Name<sep>Definition", one of " - ", " : ", " ; ". A trailing "#" marks the card
// as fixed-side (shows the front only) instead of the default random side.
private fun parseBulkImportLines(text: String, listId: String): List<FlashcardElement> {
    val separators = listOf(" - ", " : ", " ; ")
    return text.split("\n")
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .mapNotNull { line ->
            val randomSide = !line.endsWith("#")
            val processedLine = if (randomSide) line else line.dropLast(1).trim()

            val sep = separators.firstOrNull { processedLine.contains(it) } ?: return@mapNotNull null
            val index = processedLine.indexOf(sep)

            val name = processedLine.substring(0, index).trim()
            val definition = processedLine.substring(index + sep.length).trim()

            if (name.isNotBlank() && definition.isNotBlank()) {
                FlashcardElement(listId = listId, name = name, definition = definition, randomSide = randomSide)
            } else null
        }
}

@Composable
private fun FlashcardListItem(
    flashcardList: FlashcardList,
    totalCount: Int,
    dueCount: Int,
    onNavigate: () -> Unit,
    onBulkImport: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onPlay: () -> Unit,
    isDragging: Boolean = false,
    isLocked: Boolean = false,
    dragModifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by rememberHeldPressed(interactionSource)
    var showDeleteDialog by remember { mutableStateOf(false) }

    val scale = if (isDragging) 1.03f else if (isPressed) 0.90f else 1f

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .then(dragModifier)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple()
            ) { onNavigate() },
        elevation = CardDefaults.cardElevation(defaultElevation = if (isDragging) 12.dp else 6.dp),
        colors = if (isLocked) {
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
            )
        } else {
            CardDefaults.cardColors()
        }
    ) {
        Box(modifier = Modifier.fillMaxWidth().padding(16.dp)) {

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Text on the left
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        flashcardList.name,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        autoSize = TextAutoSize.StepBased(
                            minFontSize = 12.sp,
                            maxFontSize = MaterialTheme.typography.titleLarge.fontSize
                        )
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "$dueCount / $totalCount to review",
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color.Gray
                    )
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.width(80.dp)
                    ) {
                        IconButton(
                            onClick = onRename,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit")
                        }
                        IconButton(
                            onClick = { showDeleteDialog = true },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete")
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.width(80.dp)
                    ) {
                        IconButton(
                            onClick = onPlay,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = "Play")
                        }
                        IconButton(
                            onClick = onBulkImport,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "Add")
                        }
                    }
                }
            }
        }
    }

    if (showDeleteDialog) ShowAlertDialog(
        onDismiss = { showDeleteDialog = false },
        title = "You sure??",
        onCancel = { showDeleteDialog = false },
        onConfirm = {
            onDelete()
            showDeleteDialog = false
        },
        cancelText = "Whoa, no thanks",
        confirmText = "Yes, don't worry"
    )
}

@Composable
private fun BulkImportDialog(
    bulkImportText: String,
    onTextChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import cards") },
        text = {
            Column {
                Text(
                    "Paste your cards as:\nName - Definition",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                TextField(
                    value = bulkImportText,
                    onValueChange = onTextChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(200.dp),
                    placeholder = { Text("Example:\nWord 1 - Definition 1\nWord 2 - Definition 2") },
                    maxLines = 10
                )
            }
        },
        confirmButton = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clipData = clipboard.primaryClip
                    if (clipData != null && clipData.itemCount > 0) {
                        onTextChange(clipData.getItemAt(0).text?.toString() ?: "")
                    }
                }) {
                    Icon(Icons.Default.ContentPaste, contentDescription = "Paste")
                }

                MyButton(
                    text = "Cancel",
                    onClick = onDismiss,
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                    fontSize = 14.sp,
                    secondary = true
                )

                MyButton(
                    text = "Ok",
                    onClick = onConfirm,
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                    fontSize = 14.sp
                )
            }
        }
    )
}

/** Runs the day's lucky draw (the lists screen and a quick play both reach it) and toasts its result. */
@Composable
fun DailyLotteryEffect() {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        val draw = context.flashcardRepository.dailyLottery() ?: return@LaunchedEffect
        Toast.makeText(
            context,
            "Lucky draw, ${draw.card.label}: ${formatDuration(draw.waitBeforeMs)} → ${formatDuration(draw.waitAfterMs)}",
            Toast.LENGTH_LONG
        ).show()
    }
}