package com.github.damontecres.wholphin.ui.data

import android.content.Context
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.services.WatchlistService
import com.github.damontecres.wholphin.ui.launchIO
import com.github.damontecres.wholphin.ui.showToast
import com.github.damontecres.wholphin.util.ExceptionHandler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID
import javax.inject.Inject

/**
 * Supplementary [ViewModel] behind every "My List" toggle: the big My List button on the detail
 * pages and the long-press menu on cards.
 *
 * The watchlist is a local per-user list of movies/series. This VM tracks which item ids are
 * currently on the list so buttons/menus show the right state, updates optimistically, and
 * re-reads the list whenever it changes anywhere else in the app.
 */
@HiltViewModel
class WatchlistViewModel
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val watchlistService: WatchlistService,
    ) : ViewModel() {
        private val _watchlistIds = MutableStateFlow<Set<UUID>>(emptySet())
        val watchlistIds: StateFlow<Set<UUID>> = _watchlistIds

        init {
            // Re-read on every change (including the first value), so a toggle on another screen
            // is reflected here too.
            viewModelScope.launchIO {
                watchlistService.changes.collect { refresh() }
            }
        }

        fun refresh() {
            viewModelScope.launchIO {
                _watchlistIds.value = watchlistService.itemIds().toSet()
            }
        }

        fun add(itemId: UUID) {
            // Optimistic: reflect the change immediately, then confirm against the database.
            _watchlistIds.value = _watchlistIds.value + itemId
            viewModelScope.launchIO(ExceptionHandler(autoToast = true)) {
                val added = watchlistService.add(itemId)
                refresh()
                showToast(
                    context,
                    context.getString(if (added) R.string.added_to_watchlist else R.string.watchlist_add_failed),
                    Toast.LENGTH_SHORT,
                )
            }
        }

        fun remove(itemId: UUID) {
            _watchlistIds.value = _watchlistIds.value - itemId
            viewModelScope.launchIO(ExceptionHandler(autoToast = true)) {
                watchlistService.remove(itemId)
                refresh()
                showToast(context, context.getString(R.string.removed_from_watchlist), Toast.LENGTH_SHORT)
            }
        }

        fun toggle(itemId: UUID) {
            if (itemId in _watchlistIds.value) remove(itemId) else add(itemId)
        }
    }
