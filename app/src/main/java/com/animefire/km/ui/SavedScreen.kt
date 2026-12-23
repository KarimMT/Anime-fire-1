package com.animefire.km.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.animefire.km.presentation.AppViewModel

/** Favorites / history / downloads lists (persisted locally). */
@Composable
fun SavedScreen(vm: AppViewModel, key: String, go: (String) -> Unit) {
    val user by vm.user.collectAsState()
    val list = when (key) { "hist" -> user.hist; "dls" -> user.dls; else -> user.fav }
    if (list.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            EmptyBox(when (key) { "hist" -> "لا توجد مشاهدات بعد"; "dls" -> "لا توجد تحميلات بعد"; else -> "لا توجد عناصر في المفضلة" })
        }
        return
    }
    LazyVerticalGrid(
        GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { vm.clearList(key) }) { Text("مسح الكل") }
            }
        }
        items(list, key = { it.id + it.epId }) { c ->
            PosterCard(c, { go(if (c.epId.isNotEmpty()) "watch/${c.kind}/${c.id}/${c.epId}" else cardRoute(c)) }, width = 104.dp,
                progress = if (c.epId.isNotEmpty()) vm.progress(user, c.id, c.epId) else null)
        }
    }
}
