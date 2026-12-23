package com.animefire.km.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.animefire.km.domain.CatalogUseCases
import com.animefire.km.domain.toCard
import com.animefire.km.presentation.AppViewModel
import com.animefire.km.presentation.Load
import kotlinx.coroutines.CancellationException

/** A title picked from the AniList ranking: fetched from anime3rb, then its normal page is opened. */
@Composable
fun AniLookupScreen(vm: AppViewModel, id: String, open: (String) -> Unit, go: (String) -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    val state by produceState<Load<CatalogUseCases.Lookup>>(Load.Loading, id, tick) {
        value = Load.Loading
        value = try { Load.Ok(vm.uc.lookup(id)) } catch (e: CancellationException) { throw e } catch (e: Exception) { Load.Fail }
    }
    LoadBox(state, { tick++ }) { r ->
        val match = r.match
        if (match != null) LaunchedEffect(match.id) { open(cardRoute(match.toCard())) }
        else if (r.candidates.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { EmptyBox("هذا العمل غير متوفر في anime3rb") }
        else LazyVerticalGrid(
            GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) { Text("لم نجد اسماً مطابقاً تماماً، اختر العمل:") }
            items(r.candidates, key = { it.id }) { c -> PosterCard(c.toCard(), { open(cardRoute(c.toCard())) }, width = 104.dp) }
        }
    }
}
