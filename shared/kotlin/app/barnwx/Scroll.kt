package app.barnwx

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.unit.dp

/** The scrolling pages. On a computer each has a scroll bar with room beside the content; on a phone [barRoom] is 0 and Bar draws nothing. */
@Composable
fun Page(content: @Composable ColumnScope.() -> Unit) {
    val s = rememberScrollState()
    Box(Modifier.fillMaxSize()) { Column(Modifier.fillMaxSize().padding(end = barRoom).verticalScroll(s).navigationBarsPadding(), content = content); Bar(s) }
}

@Composable
fun PageList(content: LazyListScope.() -> Unit) {
    val s = rememberLazyListState()
    Box(Modifier.fillMaxSize()) { LazyColumn(Modifier.fillMaxSize().padding(end = barRoom), s, WindowInsets.navigationBars.asPaddingValues(), content = content); Bar(s) }
}

@Composable
fun PageGrid(columns: GridCells, state: LazyGridState = rememberLazyGridState(), content: LazyGridScope.() -> Unit) {
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(columns, Modifier.fillMaxSize().padding(end = barRoom), state, WindowInsets.navigationBars.asPaddingValues(), horizontalArrangement = Arrangement.spacedBy(10.dp), content = content)
        Bar(state)
    }
}

/** Tells where a mouse points, and null when it leaves. Fingers are left to the tap and drag handlers. */
fun Modifier.pointed(key: Any?, at: (Float?) -> Unit): Modifier = pointerInput(key) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(); val p = e.changes.firstOrNull() ?: continue
            if (p.type == PointerType.Mouse) when (e.type) { PointerEventType.Move, PointerEventType.Enter -> at(p.position.x); PointerEventType.Exit -> at(null) }
        }
    }
}
