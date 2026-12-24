package com.example.myapp.cars

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.myapp.LocalToolAccent
import com.example.myapp.ScreenTopBar
import com.example.myapp.ShowAlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The brands drawn as full bars with their names; the rest only as a logo and a number.
private const val NAMED_ROWS = 5

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CarCounterScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val store = remember { CarCountStore(context) }
    val writer = remember { Dispatchers.IO.limitedParallelism(1) }
    var counts by remember { mutableStateOf<CarCounts?>(null) }
    var logos by remember { mutableStateOf<Map<String, ImageVector>>(emptyMap()) }
    var adding by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val (loadedCounts, loadedLogos) = withContext(Dispatchers.IO) { store.load() to loadCarLogos(context) }
        logos = loadedLogos
        counts = loadedCounts
    }

    // Every state before a change made since the screen opened, the latest last, for the Undo button.
    var history by remember { mutableStateOf(emptyList<CarCounts>()) }
    var menuOpen by remember { mutableStateOf(false) }

    val gridState = rememberLazyGridState()

    fun save(next: CarCounts) {
        // The grid otherwise follows its first tile when the sorting moves it, and jumps.
        if (gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset == 0) {
            gridState.requestScrollToItem(0)
        }
        counts = next
        scope.launch(writer) { store.save(next) }
    }

    fun update(change: (CarCounts) -> CarCounts) {
        val previous = counts ?: return
        val next = change(previous)
        if (next == previous) return
        history = history + previous
        save(next)
    }

    val current = counts ?: CarCounts()
    val total = current.session.values.sum()
    // Most seen now first, then most seen ever, so the tiles move as the count goes.
    val order = current.brands.sortedWith(
        compareByDescending<CarBrand> { current.session[it.id] ?: 0 }.thenByDescending { current.total[it.id] ?: 0 }
    )

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ScreenTopBar(title = "Cars", onBack = onBack, titleWeight = true) {
            Text("$total", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            IconButton(
                enabled = history.isNotEmpty(),
                onClick = {
                    save(history.last())
                    history = history.dropLast(1)
                }
            ) {
                Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo")
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "More")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Reset count") },
                        enabled = total > 0,
                        onClick = {
                            menuOpen = false
                            update { it.copy(session = emptyMap()) }
                        }
                    )
                }
            }
        }
        // Drawn before the counts load, the grid would sort itself on screen and scroll after its first tile.
        if (counts == null) return@Column
        Spacer(Modifier.height(8.dp))
        Ranking(order, current.session, logos)
        Spacer(Modifier.height(12.dp))
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            state = gridState,
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(order, key = { it.id }) { brand ->
                BrandTile(
                    modifier = Modifier.animateItem(),
                    brand = brand,
                    logo = logos[brand.id],
                    count = current.session[brand.id] ?: 0,
                    onTap = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        update { it.add(brand.id, 1) }
                    },
                    onLongPress = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        update { it.add(brand.id, -1) }
                    }
                )
            }
            item(key = "add") {
                Box(
                    modifier = Modifier
                        .animateItem()
                        .aspectRatio(0.85f)
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
                        .clickable { adding = true },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Add brand", modifier = Modifier.size(32.dp))
                }
            }
        }
    }

    if (adding) {
        var name by remember { mutableStateOf("") }
        ShowAlertDialog(
            onDismiss = { adding = false },
            title = "Add brand",
            textContent = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmText = "Add",
            onConfirm = {
                adding = false
                update { it.withBrand(name) }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Ranking(order: List<CarBrand>, session: Map<String, Int>, logos: Map<String, ImageVector>) {
    val ranked = order.filter { (session[it.id] ?: 0) > 0 }
    if (ranked.isEmpty()) return
    val max = session[ranked.first().id] ?: 1
    val color = LocalToolAccent.current?.color ?: MaterialTheme.colorScheme.primary
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ranked.take(NAMED_ROWS).forEach { brand ->
            val count = session[brand.id] ?: 0
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(26.dp)) {
                BrandMark(brand, logos[brand.id], 22.dp, 9.sp)
                Text(
                    brand.name,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 8.dp).width(86.dp)
                )
                Box(modifier = Modifier.weight(1f).fillMaxHeight().padding(vertical = 4.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(count.toFloat() / max)
                            .background(color, RoundedCornerShape(4.dp))
                    )
                }
                Text(
                    "$count",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(36.dp)
                )
            }
        }
        val rest = ranked.drop(NAMED_ROWS)
        if (rest.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                rest.forEach { brand ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BrandMark(brand, logos[brand.id], 16.dp, 7.sp)
                        Text("${session[brand.id]}", fontSize = 12.sp, modifier = Modifier.padding(start = 3.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BrandTile(
    modifier: Modifier,
    brand: CarBrand,
    logo: ImageVector?,
    count: Int,
    onTap: () -> Unit,
    onLongPress: () -> Unit
) {
    val accent = LocalToolAccent.current?.color ?: MaterialTheme.colorScheme.primary
    Box(
        modifier = modifier
            .aspectRatio(0.85f)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
            .combinedClickable(onClick = onTap, onLongClick = onLongPress)
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            BrandMark(brand, logo, 48.dp, 14.sp)
            Text(
                brand.name,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp)
            )
        }
        if (count > 0) {
            Text(
                "$count",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .background(accent, RoundedCornerShape(50))
                    .padding(horizontal = 6.dp)
            )
        }
    }
}

/** The brand's logo, or its name squeezed into the same square when Simple Icons has none. */
@Composable
private fun BrandMark(brand: CarBrand, logo: ImageVector?, size: Dp, fallbackSize: TextUnit) {
    Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
        if (logo != null) {
            Icon(logo, contentDescription = brand.name, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(size))
        } else {
            Text(
                brand.name.uppercase(),
                fontSize = fallbackSize,
                fontWeight = FontWeight.Black,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
