package com.github.damontecres.wholphin.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSizeIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.ui.data.WatchlistViewModel
import java.util.UUID

/**
 * The main "My List" (watchlist) toggle on the detail pages.
 *
 * Unlike the other icon-only buttons in the row, the label is always shown so it is obvious what
 * it does and whether the title is already on the list ("Add to My List" vs "On My List").
 *
 * @param forShow true when shown on an episode/season page: the toggle acts on the whole show,
 * so the label says "show".
 */
@Composable
fun MyListButton(
    itemId: UUID,
    modifier: Modifier = Modifier,
    forShow: Boolean = false,
    watchlistViewModel: WatchlistViewModel = hiltViewModel(),
) {
    val ids by watchlistViewModel.watchlistIds.collectAsState()
    val onList = itemId in ids
    val title =
        when {
            onList && forShow -> R.string.watchlist_button_on_show
            onList -> R.string.watchlist_button_on
            forShow -> R.string.watchlist_button_add_show
            else -> R.string.watchlist_button_add
        }
    Button(
        onClick = { watchlistViewModel.toggle(itemId) },
        modifier =
            modifier.requiredSizeIn(
                minWidth = MinButtonSize,
                minHeight = MinButtonSize,
                maxHeight = MinButtonSize,
            ),
        contentPadding = DefaultButtonPadding,
    ) {
        Icon(
            imageVector = if (onList) Icons.Default.Check else Icons.Default.Add,
            contentDescription = null,
            modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.size(8.dp))
        Text(
            text = stringResource(title),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(end = 4.dp),
        )
    }
}
