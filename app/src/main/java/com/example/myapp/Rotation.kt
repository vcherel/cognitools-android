package com.example.myapp

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.StayCurrentLandscape
import androidx.compose.material.icons.filled.StayCurrentPortrait
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import kotlin.math.roundToInt

/**
 * Whether the screen holding this lies sideways. The app is upright everywhere else, so leaving the
 * screen turns it back. MainActivity handles the change itself: nothing on screen is recreated.
 */
@Composable
fun rememberSideways(): MutableState<Boolean> {
    val context = LocalContext.current
    val sideways = remember { mutableStateOf(false) }
    DisposableEffect(sideways.value) {
        val activity = context.findActivity()
        activity?.requestedOrientation =
            if (sideways.value) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
    }
    return sideways
}

@Composable
fun RotateButton(sideways: MutableState<Boolean>, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    var on by sideways
    IconButton(onClick = { on = !on }, modifier = modifier) {
        Icon(
            if (on) Icons.Default.StayCurrentPortrait else Icons.Default.StayCurrentLandscape,
            contentDescription = if (on) "Upright" else "Sideways",
            tint = tint
        )
    }
}

/** Keeps text clear of the camera hole once the screen is sideways; nothing upright. */
@Composable
fun Modifier.sideCutoutPadding(): Modifier =
    windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))

/** Rotating resizes every item, which would leave the same scroll offset pointing at another line. */
@Composable
fun KeepPlaceOnRotation(listState: LazyListState) {
    LaunchedEffect(listState) {
        var width = 0
        var index = 0
        var part = 0f
        snapshotFlow { listState.layoutInfo }.collect { info ->
            val newWidth = info.viewportSize.width
            if (width != 0 && newWidth != width) {
                width = newWidth
                listState.scrollToItem(index)
                val size = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.size
                if (size != null) listState.scrollToItem(index, (part * size).roundToInt())
            } else {
                val first = info.visibleItemsInfo.firstOrNull { it.index == listState.firstVisibleItemIndex }
                if (first != null && first.size > 0) {
                    width = newWidth
                    index = first.index
                    part = listState.firstVisibleItemScrollOffset.toFloat() / first.size
                }
            }
        }
    }
}

fun Context.findActivity(): Activity? {
    var context: Context = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}
