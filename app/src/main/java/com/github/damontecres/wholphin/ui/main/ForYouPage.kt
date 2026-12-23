package com.github.damontecres.wholphin.ui.main

import kotlinx.coroutines.flow.drop
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.HomeRowConfig
import com.github.damontecres.wholphin.preferences.UserPreferences
import com.github.damontecres.wholphin.services.BackdropService
import com.github.damontecres.wholphin.services.FavoriteWatchManager
import com.github.damontecres.wholphin.services.NavigationManager
import com.github.damontecres.wholphin.services.ServerReportService
import com.github.damontecres.wholphin.services.ThemeCatalogueService
import com.github.damontecres.wholphin.ui.components.ContextMenu
import com.github.damontecres.wholphin.ui.components.ContextMenuActions
import com.github.damontecres.wholphin.ui.components.ContextMenuDialog
import com.github.damontecres.wholphin.ui.components.ErrorMessage
import com.github.damontecres.wholphin.ui.components.LoadingPage
import com.github.damontecres.wholphin.ui.data.AddPlaylistViewModel
import com.github.damontecres.wholphin.ui.data.ItemDetailsDialog
import com.github.damontecres.wholphin.ui.data.ItemDetailsDialogInfo
import com.github.damontecres.wholphin.ui.data.RowColumn
import com.github.damontecres.wholphin.ui.data.WatchlistViewModel
import com.github.damontecres.wholphin.ui.detail.PlaylistDialog
import com.github.damontecres.wholphin.ui.launchIO
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.ui.rememberPosition
import com.github.damontecres.wholphin.ui.util.StringStringProvider
import com.github.damontecres.wholphin.util.HomeRowLoadingState
import com.github.damontecres.wholphin.util.LoadingState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject

data class ForYouState(
    val loading: LoadingState = LoadingState.Pending,
    val rows: List<HomeRowLoadingState> = emptyList(),
)

/**
 * The "For You" page: one row per themed row that is active today, in catalogue order
 */
@HiltViewModel
class ForYouViewModel
    @Inject
    constructor(
        val navigationManager: NavigationManager,
        val serverRepository: ServerRepository,
        val serverReportService: ServerReportService,
        private val themeCatalogueService: ThemeCatalogueService,
        private val favoriteWatchManager: FavoriteWatchManager,
        private val backdropService: BackdropService,
    ) : ViewModel() {
        private val _state = MutableStateFlow(ForYouState())
        val state: StateFlow<ForYouState> = _state

        private var loadJob: Job? = null

        init {
            // Kids/adults switched in Settings: show the other set straight away
            viewModelScope.launchIO {
                themeCatalogueService.changes.drop(1).collect {
                    loadJob?.join()
                    init()
                }
            }
        }

        /**
         * Load the rows. Safe to call every time the page comes back into view: once rows are on
         * screen they are swapped in place rather than blanked, so the highlight stays put.
         */
        fun init() {
            if (loadJob?.isActive == true) return
            loadJob =
                viewModelScope.launchIO {
                    if (state.value.loading != LoadingState.Success) {
                        _state.update { it.copy(loading = LoadingState.Loading) }
                    }
                    try {
                        val rows = loadRows()
                        _state.update { ForYouState(LoadingState.Success, rows) }
                    } catch (ex: CancellationException) {
                        throw ex
                    } catch (ex: Exception) {
                        Timber.e(ex, "Error loading themed rows")
                        if (state.value.loading != LoadingState.Success) {
                            _state.update { it.copy(loading = LoadingState.Error(ex)) }
                        }
                    }
                }
        }

        private suspend fun loadRows(): List<HomeRowLoadingState> {
            val userId = serverRepository.currentUser?.id
            val themes = themeCatalogueService.activeCatalogue(userId).catalogue.visibleRows
            // Two at a time: Jellyfin here has two cores (same limit as the home page)
            val semaphore = Semaphore(2)
            return coroutineScope {
                themes
                    .map { theme ->
                        async {
                            semaphore.withPermit {
                                val config = HomeRowConfig.ThemedRow(themeId = theme.id, title = theme.title)
                                val items =
                                    themeCatalogueService.fetchItems(
                                        theme,
                                        userId,
                                        config.viewOptions.useSeries,
                                    )
                                HomeRowLoadingState.Success(
                                    title = StringStringProvider(theme.title),
                                    items = items,
                                    viewOptions = config.viewOptions,
                                    rowType = config,
                                    showViewMore = false,
                                )
                            }
                        }
                    }.awaitAll()
                    // A row Jellyfin could not fill is hidden
                    .filter { it.items.isNotEmpty() }
            }
        }

        fun setWatched(
            itemId: UUID,
            watched: Boolean,
        ) {
            viewModelScope.launchIO {
                favoriteWatchManager.setWatched(itemId, watched)
                init()
            }
        }

        fun setFavorite(
            itemId: UUID,
            favorite: Boolean,
        ) {
            viewModelScope.launchIO {
                favoriteWatchManager.setFavorite(itemId, favorite)
                init()
            }
        }

        fun updateBackdrop(item: BaseItem) {
            viewModelScope.launchIO {
                backdropService.submit(item)
            }
        }
    }

@Composable
fun ForYouPage(
    preferences: UserPreferences,
    modifier: Modifier = Modifier,
    viewModel: ForYouViewModel = hiltViewModel(),
    playlistViewModel: AddPlaylistViewModel = hiltViewModel(),
    watchlistViewModel: WatchlistViewModel = hiltViewModel(),
) {
    LifecycleStartEffect(Unit) {
        viewModel.init()
        onStopOrDispose { }
    }
    val state by viewModel.state.collectAsState()

    var showContextMenu by remember { mutableStateOf<ContextMenu?>(null) }
    var overviewDialog by remember { mutableStateOf<ItemDetailsDialogInfo?>(null) }
    var showPlaylistDialog by remember { mutableStateOf<UUID?>(null) }
    val playlistState by playlistViewModel.playlistState.collectAsState()

    when (val st = state.loading) {
        is LoadingState.Error -> {
            ErrorMessage(st, modifier)
        }

        LoadingState.Loading,
        LoadingState.Pending,
        -> {
            LoadingPage(modifier)
        }

        LoadingState.Success -> {
            if (state.rows.isEmpty()) {
                Box(modifier = modifier.fillMaxSize()) {
                    Text(
                        text = stringResource(R.string.for_you_empty),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            } else {
                var position by rememberPosition()
                // The set of rows can shrink (a theme ended, or the profile switched between kids
                // and adults): never leave the highlight pointing at a row that is gone
                LaunchedEffect(state.rows.size) {
                    if (position.row >= state.rows.size) position = RowColumn(0, 0)
                }
                val contextActions =
                    remember {
                        ContextMenuActions(
                            navigateTo = viewModel.navigationManager::navigateTo,
                            onClickWatch = viewModel::setWatched,
                            onClickFavorite = viewModel::setFavorite,
                            onClickAddPlaylist = { itemId ->
                                playlistViewModel.loadPlaylists()
                                showPlaylistDialog = itemId
                            },
                            onSendMediaInfo = viewModel.serverReportService::sendMediaReportFor,
                            onDeleteItem = {
                                // Not offered on this page
                            },
                            onShowOverview = { overviewDialog = ItemDetailsDialogInfo(it) },
                            onChooseVersion = { _, _ ->
                                // Not supported on this page
                            },
                            onChooseTracks = {
                                // Not supported on this page
                            },
                            onClearChosenStreams = {
                                // Not supported on this page
                            },
                            onClickAddWatchlist = watchlistViewModel::add,
                            onClickRemoveWatchlist = watchlistViewModel::remove,
                        )
                    }
                HomePageContent(
                    homeRows = state.rows,
                    position = position,
                    onFocusPosition = { position = it },
                    onClickItem = { clickedPosition, item ->
                        position = clickedPosition
                        viewModel.navigationManager.navigateTo(item.destination())
                    },
                    onLongClickItem = { clickedPosition, item ->
                        position = clickedPosition
                        showContextMenu =
                            ContextMenu.ForBaseItem(
                                fromLongClick = true,
                                item = item,
                                chosenStreams = null,
                                showGoTo = true,
                                showStreamChoices = false,
                                canDelete = false,
                                canRemoveContinueWatching = false,
                                canRemoveNextUp = false,
                                canRemoveWatchlist = item.id in watchlistViewModel.watchlistIds.value,
                                actions = contextActions,
                            )
                    },
                    onClickPlay = { _, item ->
                        viewModel.navigationManager.navigateTo(Destination.Playback(item))
                    },
                    showClock = preferences.appPreferences.interfacePreferences.showClock,
                    onUpdateBackdrop = viewModel::updateBackdrop,
                    showLogo = preferences.appPreferences.interfacePreferences.showLogos,
                    showViewMore = false,
                    modifier = modifier,
                )
            }
        }
    }
    overviewDialog?.let { info ->
        ItemDetailsDialog(
            info = info,
            showFilePath = false,
            onDismissRequest = { overviewDialog = null },
        )
    }
    showContextMenu?.let { contextMenu ->
        ContextMenuDialog(
            onDismissRequest = { showContextMenu = null },
            getMediaSource = null,
            contextMenu = contextMenu,
            preferredSubtitleLanguage = null,
        )
    }
    showPlaylistDialog?.let { itemId ->
        PlaylistDialog(
            title = stringResource(R.string.add_to_playlist),
            state = playlistState,
            onDismissRequest = { showPlaylistDialog = null },
            onClick = {
                playlistViewModel.addToPlaylist(it.id, itemId)
                showPlaylistDialog = null
            },
            createEnabled = true,
            onCreatePlaylist = {
                playlistViewModel.createPlaylistAndAddItem(it, itemId)
                showPlaylistDialog = null
            },
            onSearch = playlistViewModel::loadPlaylists,
            elevation = 3.dp,
        )
    }
}
