package com.github.damontecres.wholphin.services

import androidx.core.net.toUri
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.HomeRowConfig
import com.github.damontecres.wholphin.data.model.ServerUserConfig
import com.github.damontecres.wholphin.data.model.createGenreDestination
import com.github.damontecres.wholphin.data.model.createStudioDestination
import com.github.damontecres.wholphin.preferences.HomePagePreferences
import com.github.damontecres.wholphin.services.hilt.AuthOkHttpClient
import com.github.damontecres.wholphin.ui.HomeItemFields
import com.github.damontecres.wholphin.ui.ProgramItemFields
import com.github.damontecres.wholphin.ui.components.getGenreImageMap
import com.github.damontecres.wholphin.ui.formatTypeName
import com.github.damontecres.wholphin.ui.main.settings.Library
import com.github.damontecres.wholphin.ui.playback.getTypeFor
import com.github.damontecres.wholphin.ui.toBaseItems
import com.github.damontecres.wholphin.ui.util.ResArgStringProvider
import com.github.damontecres.wholphin.ui.util.ResProviderStringProvider
import com.github.damontecres.wholphin.ui.util.ResStringProvider
import com.github.damontecres.wholphin.ui.util.StringStringProvider
import com.github.damontecres.wholphin.util.ApiRequestPager
import com.github.damontecres.wholphin.util.GetArtistsHandler
import com.github.damontecres.wholphin.util.GetGenresRequestHandler
import com.github.damontecres.wholphin.util.GetItemsRequestHandler
import com.github.damontecres.wholphin.util.GetLiveTvChannelsRequestHandler
import com.github.damontecres.wholphin.util.GetPersonsHandler
import com.github.damontecres.wholphin.util.GetProgramsDtoHandler
import com.github.damontecres.wholphin.util.GetRecordingsRequestHandler
import com.github.damontecres.wholphin.util.GetStudiosRequestHandler
import com.github.damontecres.wholphin.util.HomeRowLoadingState
import com.github.damontecres.wholphin.util.HomeRowLoadingState.Success
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.decodeFromStream
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.extensions.liveTvApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.DateTime
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemDtoQueryResult
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.CollectionType
import org.jellyfin.sdk.model.api.GetProgramsDto
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.SortOrder
import org.jellyfin.sdk.model.api.request.GetArtistsRequest
import org.jellyfin.sdk.model.api.request.GetGenresRequest
import org.jellyfin.sdk.model.api.request.GetItemsRequest
import org.jellyfin.sdk.model.api.request.GetLatestMediaRequest
import org.jellyfin.sdk.model.api.request.GetLiveTvChannelsRequest
import org.jellyfin.sdk.model.api.request.GetPersonsRequest
import org.jellyfin.sdk.model.api.request.GetRecordingsRequest
import org.jellyfin.sdk.model.api.request.GetStudiosRequest
import timber.log.Timber
import com.github.damontecres.wholphin.util.UnplayedFilter
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

@OptIn(ExperimentalSerializationApi::class)
@Singleton
class HomeDataService
    @Inject
    constructor(
        private val api: ApiClient,
        @param:AuthOkHttpClient private val authOkHttpClient: OkHttpClient,
        private val serverRepository: ServerRepository,
        private val latestNextUpService: LatestNextUpService,
        private val imageUrlService: ImageUrlService,
        private val suggestionService: SuggestionService,
        private val watchlistService: WatchlistService,
        private val themeCatalogueService: ThemeCatalogueService,
        // Custom: the New-episodes hand-off reads the current layout, and inline suggestions reuse
        // the taste ranking from the default-layout builder.
        private val homeSettingsService: HomeSettingsService,
    ) {
        /**
         * Fetch the data from the server for a given [HomeRowConfig]
         */
        suspend fun fetchDataForRow(
            row: HomeRowConfig,
            scope: CoroutineScope,
            prefs: HomePagePreferences,
            userDto: ServerUserConfig,
            libraries: List<Library>,
            limit: Int = prefs.maxItemsPerRow,
            isRefresh: Boolean,
            usePaging: Boolean = false,
        ): HomeRowLoadingState =
            filterUnreleased(
                prefs,
                when (row) {
                is HomeRowConfig.ContinueWatching -> {
                    val resume =
                        latestNextUpService.getResume(
                            userDto.id,
                            limit,
                            true,
                            row.viewOptions.useSeries,
                        )

                    Success(
                        title = ResStringProvider(R.string.continue_watching),
                        items = resume,
                        viewOptions = row.viewOptions,
                        rowType = row,
                        showViewMore = resume.size >= limit,
                    )
                }

                is HomeRowConfig.NextUp -> {
                    val nextUp =
                        latestNextUpService.getNextUp(
                            userDto.id,
                            limit,
                            prefs.enableRewatchingNextUp,
                            false,
                            prefs.maxDaysNextUp,
                            row.viewOptions.useSeries,
                        )

                    Success(
                        title = ResStringProvider(R.string.next_up),
                        items = nextUp,
                        viewOptions = row.viewOptions,
                        rowType = row,
                        showViewMore = nextUp.size >= limit,
                    )
                }

                is HomeRowConfig.ContinueWatchingCombined -> {
                    val resume =
                        latestNextUpService.getResume(
                            userDto.id,
                            limit,
                            true,
                            row.viewOptions.useSeries,
                        )
                    // When the layout also carries a "New episodes" row, that row owns every show
                    // whose next episode aired recently - without this hand-off the same show sits
                    // in both rows, which is the duplicate users actually see. Work the hand-off out
                    // from the same wide list that row uses, via the same function, so the two agree
                    // exactly rather than approximately.
                    val newEpisodesRowPresent =
                        homeSettingsService.currentSettings.value.rows.any { it.config is HomeRowConfig.NewEpisodes }
                    val nextUpFetched =
                        latestNextUpService.getNextUp(
                            userDto.id,
                            if (newEpisodesRowPresent) newEpisodesFetchLimit(limit) else limit,
                            prefs.enableRewatchingNextUp,
                            false,
                            prefs.maxDaysNextUp,
                            row.viewOptions.useSeries,
                        )
                    val nextUp =
                        if (newEpisodesRowPresent) {
                            val ownedByNewEpisodes =
                                newEpisodesSelection(nextUpFetched, limit)
                                    .mapNotNull { it.data.seriesId }
                                    .toSet()
                            nextUpFetched
                                .filterNot { item ->
                                    item.data.seriesId?.let { it in ownedByNewEpisodes } == true
                                }.take(limit)
                        } else {
                            nextUpFetched
                        }
                    val combined = latestNextUpService.buildCombined(resume, nextUp)

                    Success(
                        title = ResStringProvider(R.string.continue_watching),
                        items = combined.take(limit),
                        viewOptions = row.viewOptions,
                        rowType = row,
                        showViewMore = combined.size >= limit,
                    )
                }

                is HomeRowConfig.Genres -> {
                    val request =
                        GetGenresRequest(
                            parentId = row.parentId,
                            userId = userDto.id,
                            limit = limit,
                        )
                    val items =
                        GetGenresRequestHandler
                            .execute(api, request)
                            .content.items
                    val genreIds = items.map { it.id }
                    val genreImages =
                        getGenreImageMap(
                            api = api,
                            userId = serverRepository.currentUser?.id,
                            scope = scope,
                            imageUrlService = imageUrlService,
                            genres = genreIds,
                            parentId = row.parentId,
                            includeItemTypes = null,
                            cardWidthPx = null,
                            useCache = isRefresh,
                        )
                    val library =
                        libraries
                            .firstOrNull { it.itemId == row.parentId }

                    val title =
                        library?.name?.let { ResArgStringProvider(R.string.genres_in, it) }
                            ?: ResStringProvider(R.string.genres)
                    val genres =
                        items.map {
                            BaseItem(
                                it,
                                false,
                                genreImages[it.id],
                                createGenreDestination(
                                    genreId = it.id,
                                    genreName = it.name ?: "",
                                    parentId = row.parentId,
                                    parentName = library?.name,
                                    includeItemTypes = library?.includeItemTypes,
                                    collectionType =
                                        library?.collectionType
                                            ?: CollectionType.UNKNOWN,
                                ),
                            )
                        }

                    Success(
                        title,
                        genres,
                        viewOptions = row.viewOptions,
                        rowType = row,
                        showViewMore = genres.size >= limit,
                    )
                }

                is HomeRowConfig.Studios -> {
                    val request =
                        GetStudiosRequest(
                            parentId = row.parentId,
                            userId = userDto.id,
                            limit = limit,
                            includeItemTypes = listOf(BaseItemKind.SERIES),
                        )
                    val items =
                        GetStudiosRequestHandler
                            .execute(api, request)
                            .content.items
                    val library =
                        libraries
                            .firstOrNull { it.itemId == row.parentId }
                    val title =
                        library?.name?.let { ResArgStringProvider(R.string.studios_in, it) }
                            ?: ResStringProvider(R.string.studios)
                    val studios =
                        items.map {
                            val imageUrl =
                                imageUrlService.getItemImageUrl(
                                    itemId = it.id,
                                    imageType = ImageType.THUMB,
                                    tag = it.imageTags?.get(ImageType.THUMB),
                                )
                            BaseItem(
                                it,
                                false,
                                imageUrl,
                                createStudioDestination(
                                    studioId = it.id,
                                    name = it.name ?: "",
                                    parentId = row.parentId,
                                    parentName = library?.name,
                                    includeItemTypes = library?.includeItemTypes,
                                ),
                            )
                        }

                    Success(
                        title,
                        studios,
                        rowType = row,
                        viewOptions = row.viewOptions,
                        showViewMore = studios.size >= limit,
                    )
                }

                is HomeRowConfig.RecentlyAdded -> {
                    val library = libraries.firstOrNull { it.itemId == row.parentId }
                    val title = getRecentlyAddedTitle(library?.name)
                    val request =
                        GetLatestMediaRequest(
                            fields = library.itemFields,
                            imageTypeLimit = 1,
                            parentId = row.parentId,
                            groupItems = true,
                            limit = limit,
                            isPlayed = null, // Server will handle user's preference
                        )
                    val latest =
                        api.userLibraryApi
                            .getLatestMedia(request)
                            .content
                            .map { BaseItem(it, row.viewOptions.useSeries) }
                            .let {
                                Success(
                                    title,
                                    it,
                                    row.viewOptions,
                                    rowType = row,
                                    showViewMore = it.size >= limit,
                                )
                            }
                    latest
                }

                is HomeRowConfig.RecentlyReleased -> {
                    val library = libraries.firstOrNull { it.itemId == row.parentId }
                    val title =
                        library?.name?.let {
                            ResArgStringProvider(R.string.recently_released_in, it)
                        } ?: ResStringProvider(R.string.recently_released)
                    val request =
                        GetItemsRequest(
                            parentId = row.parentId,
                            limit = limit,
                            sortBy =
                                listOf(
                                    ItemSortBy.PREMIERE_DATE,
                                    ItemSortBy.SERIES_SORT_NAME,
                                    ItemSortBy.AIRED_EPISODE_ORDER,
                                ),
                            sortOrder =
                                listOf(
                                    SortOrder.DESCENDING,
                                    SortOrder.ASCENDING,
                                    SortOrder.DESCENDING,
                                ),
                            fields = library.itemFields,
                            recursive = true,
                            maxPremiereDate = LocalDateTime.now(),
                            isUnaired = false,
                        )
                    if (usePaging) {
                        ApiRequestPager(
                            api,
                            request,
                            GetItemsRequestHandler,
                            scope,
                            useSeriesForPrimary = row.viewOptions.useSeries,
                        ).init()
                    } else {
                        GetItemsRequestHandler
                            .execute(api, request)
                            .content.items
                            .map { BaseItem(it, row.viewOptions.useSeries) }
                    }.let {
                        Success(
                            title,
                            it,
                            row.viewOptions,
                            rowType = row,
                            showViewMore = it.size >= limit,
                        )
                    }
                }

                is HomeRowConfig.ByParent -> {
                    val library = libraries.firstOrNull { it.itemId == row.parentId }
                    val request =
                        GetItemsRequest(
                            userId = userDto.id,
                            parentId = row.parentId,
                            recursive = row.recursive,
                            sortBy =
                                row.sort?.let {
                                    buildList {
                                        if (it.sort == ItemSortBy.RANDOM) {
                                            add(ItemSortBy.SORT_NAME)
                                            add(ItemSortBy.RANDOM)
                                        } else {
                                            add(it.sort)
                                            if (it.sort != ItemSortBy.SORT_NAME) {
                                                add(ItemSortBy.SORT_NAME)
                                            }
                                        }
                                    }
                                },
                            sortOrder =
                                row.sort?.let {
                                    buildList {
                                        if (it.sort == ItemSortBy.RANDOM) {
                                            add(SortOrder.ASCENDING)
                                            add(it.direction)
                                        } else {
                                            add(it.direction)
                                            if (it.sort != ItemSortBy.SORT_NAME) {
                                                add(SortOrder.ASCENDING)
                                            }
                                        }
                                    }
                                },
                            limit = limit,
                            fields = library.itemFields,
                        )

                    // Not using getItemName because we want to throw the 404
                    val title =
                        api.userLibraryApi
                            .getItem(
                                userId = serverRepository.currentUser?.id,
                                itemId = row.parentId,
                            ).content.name
                            ?.let { StringStringProvider(it) }
                            ?: ResStringProvider(R.string.collection)
                    if (usePaging) {
                        ApiRequestPager(
                            api,
                            request,
                            GetItemsRequestHandler,
                            scope,
                            useSeriesForPrimary = row.viewOptions.useSeries,
                        ).init()
                    } else {
                        GetItemsRequestHandler
                            .execute(api, request)
                            .content.items
                            .map { BaseItem(it, row.viewOptions.useSeries) }
                    }.let {
                        Success(
                            title,
                            it,
                            row.viewOptions,
                            rowType = row,
                            showViewMore = it.size >= limit,
                        )
                    }
                }

                is HomeRowConfig.GetItems -> {
                    val rowRequest =
                        row.filter.asGetItemsRequest().copy(
                            userId = userDto.id,
                            limit = limit,
                            fields = HomeItemFieldsBoxSets,
                        ).let {
                            // Skip the expensive server-side total count when only the first page is shown
                            if (usePaging) it else it.copy(enableTotalRecordCount = false)
                        }
                    // Saved layouts still carry isPlayed=false inside their stored request, so this
                    // has to happen here at fetch time - fixing it where rows are *created* would
                    // only ever help a freshly generated layout.
                    val filterHere = UnplayedFilter.appliesTo(rowRequest)
                    val request = if (filterHere) UnplayedFilter.rewrite(rowRequest) else rowRequest
                    if (usePaging) {
                        // The "view more" grid pages through the server's own results, so it cannot
                        // drop watched items here; it shows everything matching the row.
                        ApiRequestPager(
                            api,
                            request,
                            GetItemsRequestHandler,
                            scope,
                            useSeriesForPrimary = row.viewOptions.useSeries,
                        ).init()
                    } else {
                        GetItemsRequestHandler
                            .execute(api, request)
                            .content.items
                            .let { items ->
                                if (filterHere) {
                                    UnplayedFilter.apply(items, rowRequest.limit)
                                } else {
                                    items
                                }
                            }.map { BaseItem(it, row.viewOptions.useSeries) }
                    }.let {
                        Success(
                            StringStringProvider(row.name),
                            it,
                            row.viewOptions,
                            rowType = row,
                            showViewMore = it.size >= limit,
                        )
                    }
                }

                is HomeRowConfig.Favorite -> {
                    val title =
                        ResProviderStringProvider(
                            R.string.favorite_items_title,
                            ResStringProvider(formatTypeName(row.kind)),
                        )
                    val resultList =
                        when (row.kind) {
                            BaseItemKind.PERSON -> {
                                val request =
                                    GetPersonsRequest(
                                        userId = userDto.id,
                                        limit = limit,
                                        fields = HomeItemFields,
                                        isFavorite = true,
                                        enableImages = true,
                                        enableImageTypes = listOf(ImageType.PRIMARY),
                                    )

                                GetPersonsHandler.execute(api, request).toBaseItems()
                            }

                            BaseItemKind.MUSIC_ARTIST -> {
                                val request =
                                    GetArtistsRequest(
                                        userId = userDto.id,
                                        limit = limit,
                                        fields = HomeItemFields,
                                        isFavorite = true,
                                    )
                                if (usePaging) {
                                    ApiRequestPager(
                                        api,
                                        request,
                                        GetArtistsHandler,
                                        scope,
                                        useSeriesForPrimary = row.viewOptions.useSeries,
                                    ).init()
                                } else {
                                    GetArtistsHandler
                                        .execute(api, request)
                                        .toBaseItems(row.viewOptions.useSeries)
                                }
                            }

                            else -> {
                                val fields =
                                    if (row.kind == BaseItemKind.BOX_SET) {
                                        HomeItemFieldsBoxSets
                                    } else {
                                        HomeItemFields
                                    }
                                val request =
                                    GetItemsRequest(
                                        userId = userDto.id,
                                        recursive = true,
                                        limit = limit,
                                        fields = fields,
                                        includeItemTypes = listOf(row.kind),
                                        isFavorite = true,
                                    )
                                if (usePaging) {
                                    ApiRequestPager(
                                        api,
                                        request,
                                        GetItemsRequestHandler,
                                        scope,
                                        useSeriesForPrimary = row.viewOptions.useSeries,
                                    ).init()
                                } else {
                                    GetItemsRequestHandler
                                        .execute(api, request)
                                        .toBaseItems(row.viewOptions.useSeries)
                                }
                            }
                        }
                    resultList.let {
                        Success(
                            title,
                            it,
                            row.viewOptions,
                            rowType = row,
                            showViewMore = it.size >= limit,
                        )
                    }
                }

                is HomeRowConfig.Recordings -> {
                    val request =
                        GetRecordingsRequest(
                            userId = userDto.id,
                            isInProgress = true,
                            fields = HomeItemFields,
                            limit = limit,
                            enableImages = true,
                            enableUserData = true,
                            enableTotalRecordCount = false,
                        )
                    if (usePaging) {
                        ApiRequestPager(
                            api,
                            request,
                            GetRecordingsRequestHandler,
                            scope,
                            useSeriesForPrimary = row.viewOptions.useSeries,
                        ).init()
                    } else {
                        api.liveTvApi
                            .getRecordings(request)
                            .content.items
                            .map { BaseItem(it, row.viewOptions.useSeries) }
                    }.let {
                        Success(
                            ResStringProvider(R.string.active_recordings),
                            it,
                            row.viewOptions,
                            rowType = row,
                            showViewMore = it.size >= limit,
                        )
                    }
                }

                is HomeRowConfig.TvPrograms -> {
                    val request =
                        GetProgramsDto(
                            userId = userDto.id,
                            fields = ProgramItemFields,
                            limit = limit,
                            enableUserData = true,
                            enableImages = true,
                            enableImageTypes = listOf(ImageType.PRIMARY, ImageType.LOGO),
                            imageTypeLimit = 1,
                            isAiring = true,
                            minEndDate = DateTime.now().plusMinutes(1),
                        )
                    if (usePaging) {
                        ApiRequestPager(
                            api,
                            request,
                            GetProgramsDtoHandler,
                            scope,
                            useSeriesForPrimary = row.viewOptions.useSeries,
                        ).init()
                    } else {
                        api.liveTvApi
                            .getPrograms(request)
                            .content.items
                            .map { BaseItem(it, row.viewOptions.useSeries) }
                    }.let {
                        Success(
                            ResStringProvider(R.string.watch_live),
                            it,
                            row.viewOptions,
                            rowType = row,
                            showViewMore = it.size >= limit,
                        )
                    }
                }

                is HomeRowConfig.TvChannels -> {
                    val request =
                        GetLiveTvChannelsRequest(
                            userId = userDto.id,
                            fields = HomeItemFields,
                            limit = limit,
                            enableImages = true,
                        )
                    if (usePaging) {
                        ApiRequestPager(
                            api,
                            request,
                            GetLiveTvChannelsRequestHandler,
                            scope,
                            useSeriesForPrimary = row.viewOptions.useSeries,
                        ).init()
                    } else {
                        api.liveTvApi
                            .getLiveTvChannels(request)
                            .toBaseItems(api, row.viewOptions.useSeries)
                    }.let {
                        Success(
                            ResStringProvider(R.string.channels),
                            it,
                            row.viewOptions,
                            rowType = row,
                            showViewMore = it.size >= limit,
                        )
                    }
                }

                is HomeRowConfig.Suggestions -> {
                    val library =
                        api.userLibraryApi
                            .getItem(itemId = row.parentId)
                            .content
                    val title = ResArgStringProvider(R.string.suggestions_for, library.name ?: "")
                    val itemKind = SuggestionsWorker.getTypeForCollection(library.collectionType)
                    if (itemKind != null) {
                        // Compute recommendations inline from the user's most-watched genres rather
                        // than the background SuggestionsWorker. The worker is async + cached and on a
                        // cold cache left the row stuck on "Loading" (and, by holding a load slot,
                        // starved the other rows and the settings editor's preview). This is a single
                        // fast query: a random mix of unplayed titles across the genres they watch most.
                        val topGenres =
                            homeSettingsService.rankedGenres(userDto.id, row.parentId, itemKind, 5).map { it.first }
                        val items =
                            if (topGenres.isEmpty()) {
                                emptyList()
                            } else {
                                val suggestionRequest =
                                    GetItemsRequest(
                                        parentId = row.parentId,
                                        userId = userDto.id,
                                        includeItemTypes = listOf(itemKind),
                                        genreIds = topGenres,
                                        isPlayed = false,
                                        recursive = true,
                                        sortBy = listOf(ItemSortBy.RANDOM),
                                        limit = limit,
                                        enableTotalRecordCount = false,
                                    )
                                // Random + unwatched on a series is the worst case of all: 9s with
                                // genres, 19s without. See [UnplayedFilter].
                                val filterHere = UnplayedFilter.appliesTo(suggestionRequest)
                                GetItemsRequestHandler
                                    .execute(
                                        api,
                                        if (filterHere) {
                                            UnplayedFilter.rewrite(suggestionRequest)
                                        } else {
                                            suggestionRequest
                                        },
                                    ).content.items
                                    .let { if (filterHere) UnplayedFilter.apply(it, limit) else it }
                                    .map { BaseItem(it, row.viewOptions.useSeries) }
                            }
                        Success(
                            title,
                            items,
                            row.viewOptions,
                            rowType = row,
                            showViewMore = items.size >= limit,
                        )
                    } else {
                        HomeRowLoadingState.Error(
                            title = title,
                            message = "Unsupported type ${library.collectionType}",
                        )
                    }
                }

                is HomeRowConfig.NewEpisodes -> {
                    val title = ResStringProvider(R.string.new_episodes)
                    val items =
                        newEpisodesSelection(
                            latestNextUpService.getNextUp(
                                userDto.id,
                                newEpisodesFetchLimit(limit),
                                prefs.enableRewatchingNextUp,
                                false,
                                prefs.maxDaysNextUp,
                                row.viewOptions.useSeries,
                            ),
                            limit,
                        )
                    Success(
                        title,
                        items,
                        row.viewOptions,
                        rowType = row,
                        showViewMore = items.size >= limit,
                    )
                }

                is HomeRowConfig.Watchlist -> {
                    val title = ResStringProvider(R.string.watchlist_title)
                    val items =
                        watchlistService
                            .items(userDto.id, HomeItemFields)
                            // Hide-but-keep: watched items drop out of view but stay on the list
                            .filter { it.userData?.played != true }
                            .map { BaseItem(it, row.viewOptions.useSeries) }
                    Success(
                        title,
                        items,
                        row.viewOptions,
                        rowType = row,
                        showViewMore = items.size >= limit,
                    )
                }

                is HomeRowConfig.CustomEndpoint -> {
                    val title = StringStringProvider(row.title)
                    try {
                        val items =
                            fetchCustomEndpointItems(row)
                                .map { BaseItem(it, row.viewOptions.useSeries) }
                        Success(title, items, row.viewOptions, rowType = row)
                    } catch (ex: Exception) {
                        Timber.w(ex, "Custom endpoint %s failed", row.endpoint)
                        HomeRowLoadingState.Error(title, exception = ex)
                    }
                }

                is HomeRowConfig.ThemedRow -> {
                    // Only rows the catalogue lists as active today, with enough ready items
                    val themes = themeCatalogueService.activeCatalogue(userDto.id).catalogue.visibleRows
                    val themeId = row.themeId
                    if (themeId == null) {
                        // "All active themes" outside the home page (the home page swaps it for
                        // one row per theme before loading): one combined row
                        val items =
                            themes
                                .flatMap { themeCatalogueService.fetchItems(it, userDto.id, row.viewOptions.useSeries) }
                                .distinctBy { it.id }
                                .take(limit)
                        Success(
                            ResStringProvider(R.string.themed_rows_all),
                            items,
                            row.viewOptions,
                            rowType = row,
                            showViewMore = false,
                        )
                    } else {
                        val theme = themes.firstOrNull { it.id == themeId }
                        val items =
                            theme
                                ?.let { themeCatalogueService.fetchItems(it, userDto.id, row.viewOptions.useSeries) }
                                .orEmpty()
                        Success(
                            StringStringProvider(theme?.title ?: row.title ?: themeId),
                            items,
                            row.viewOptions,
                            rowType = row,
                            showViewMore = false,
                        )
                    }
                }
                },
            )

        /**
         * The episodes the "New episodes" row shows, worked out from a wide next-up list.
         *
         * "Next up" for the shows you actually follow is the right source, but it has to be trimmed
         * to episodes that genuinely aired recently (within ~6 months) or old episodes of
         * long-running shows (e.g. restarting South Park at season 10) turn up as "new". The filter
         * is on the EPISODE's air date, not the series', so a real new episode of an old show still
         * counts.
         *
         * Lives on its own because the combined continue-watching row calls it too, to find out
         * which shows this row is taking. One function, so the two rows cannot drift apart and
         * start showing the same show again.
         */
        private fun newEpisodesSelection(
            nextUp: List<BaseItem>,
            limit: Int,
        ): List<BaseItem> {
            val cutoff = LocalDateTime.now().minusMonths(6)
            return nextUp
                .filter { item -> item.data.premiereDate?.let { it >= cutoff } ?: false }
                .distinctBy { it.data.seriesId }
                .take(limit)
        }

        /**
         * How much next up [newEpisodesSelection] needs fetched to fill a row of [limit], given the
         * air-date filter throws most of it away.
         */
        private fun newEpisodesFetchLimit(limit: Int) = maxOf(limit * 6, 60)

        /**
         * Client-side safety net: unless the user has opted in to seeing unreleased content, drop
         * items whose premiere/air date is still in the future from any row. Backs up the
         * server-side (Jellyfin) fix so not-yet-released titles never leak into the home view.
         */
        private fun filterUnreleased(
            prefs: HomePagePreferences,
            state: HomeRowLoadingState,
        ): HomeRowLoadingState =
            if (prefs.showUnreleased || state !is Success) {
                state
            } else {
                val now = LocalDateTime.now()
                state.copy(
                    items =
                        state.items.filterNot { item ->
                            item?.data?.premiereDate?.let { it > now } ?: false
                        },
                )
            }

        private suspend fun fetchCustomEndpointItems(row: HomeRowConfig.CustomEndpoint): List<BaseItemDto> {
            val base =
                api.baseUrl?.toHttpUrlOrNull()
                    ?: throw IllegalStateException("Jellyfin baseUrl not set")
            val endpointUri = row.endpoint.toUri()
            if (!endpointUri.isRelative) {
                throw IllegalArgumentException("Custom endpoint must be an path relative to Jellyfin baseUrl: ${row.endpoint}")
            }
            val params =
                buildMap {
                    serverRepository.currentUser
                        ?.id
                        ?.toString()
                        ?.let { put("userId", it) }
                    row.query?.forEach { put(it.key, it.value) }
                }
            val resolved =
                base
                    .resolve(row.endpoint)
                    ?.newBuilder()
                    ?.apply {
                        params.forEach { (k, v) -> addQueryParameter(k, v) }
                    }?.build()
                    ?: throw IllegalStateException("Could not resolve endpoint: ${row.endpoint}")
            val request =
                Request
                    .Builder()
                    .url(resolved)
                    .get()
                    .apply {
                        row.headers?.forEach { header(it.key, it.value) }
                    }.build()
            val response =
                authOkHttpClient
                    .newCall(request)
                    .execute()
            return response.use {
                if (!it.isSuccessful) {
                    throw InvalidStatusException(it.code, null)
                }
                val queryResult =
                    HomeSettingsService.jsonParser.decodeFromStream<BaseItemDtoQueryResult>(it.body.byteStream())
                Timber.v("Got %s items from custom endpoint", queryResult.items.size)
                queryResult.items
            }
        }
    }

private val Library?.itemFields: List<ItemFields>
    get() =
        if (this?.type == BaseItemKind.COLLECTION_FOLDER && this.collectionType == CollectionType.BOXSETS) {
            // Get child count to show in the header
            HomeItemFieldsBoxSets
        } else {
            HomeItemFields
        }

private val Library.includeItemTypes: List<BaseItemKind>?
    get() =
        collectionType.let { collectionType ->
            getTypeFor(collectionType)?.let { type -> listOf(type) }
        }

private val HomeItemFieldsBoxSets get() = HomeItemFields + listOf(ItemFields.CHILD_COUNT)
