package com.github.damontecres.wholphin.ui.playback

import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.compose.ui.unit.Density
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.session.MediaSession
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.size.Size
import com.github.damontecres.wholphin.data.ItemPlaybackDao
import com.github.damontecres.wholphin.data.ItemPlaybackRepository
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.Chapter
import com.github.damontecres.wholphin.data.model.Playlist
import com.github.damontecres.wholphin.data.model.PlaylistItem
import com.github.damontecres.wholphin.data.model.SeriesTrackChoiceType
import com.github.damontecres.wholphin.data.model.TrackIndex
import com.github.damontecres.wholphin.mpv.MpvPlayer
import com.github.damontecres.wholphin.preferences.AppPreference
import com.github.damontecres.wholphin.preferences.PlayerBackend
import com.github.damontecres.wholphin.preferences.ShowNextUpWhen
import com.github.damontecres.wholphin.preferences.SkipSegmentBehavior
import com.github.damontecres.wholphin.preferences.UserPreferences
import com.github.damontecres.wholphin.preferences.enabled
import com.github.damontecres.wholphin.services.DatePlayedService
import com.github.damontecres.wholphin.services.DeviceProfileService
import com.github.damontecres.wholphin.services.ImageUrlService
import com.github.damontecres.wholphin.services.MusicService
import com.github.damontecres.wholphin.services.NavigationManager
import com.github.damontecres.wholphin.services.PlayerFactory
import com.github.damontecres.wholphin.services.PlaylistCreationResult
import com.github.damontecres.wholphin.services.PlaylistCreator
import com.github.damontecres.wholphin.services.RefreshRateService
import com.github.damontecres.wholphin.services.ScreensaverService
import com.github.damontecres.wholphin.services.StreamChoiceService
import com.github.damontecres.wholphin.services.UserPreferencesService
import com.github.damontecres.wholphin.ui.formatBitrate
import com.github.damontecres.wholphin.ui.gt
import com.github.damontecres.wholphin.ui.isNotNullOrBlank
import com.github.damontecres.wholphin.ui.launchDefault
import com.github.damontecres.wholphin.ui.launchIO
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.ui.onMain
import com.github.damontecres.wholphin.ui.preferences.subtitle.SubtitleSettings.applyToMpv
import com.github.damontecres.wholphin.ui.seekBack
import com.github.damontecres.wholphin.ui.seekForward
import com.github.damontecres.wholphin.ui.showToast
import com.github.damontecres.wholphin.util.ExceptionHandler
import com.github.damontecres.wholphin.util.LoadingState
import com.github.damontecres.wholphin.util.PlaybackItemState
import com.github.damontecres.wholphin.util.TrackActivityPlaybackListener
import com.github.damontecres.wholphin.util.WholphinDispatchers
import com.github.damontecres.wholphin.util.checkForSupport
import com.github.damontecres.wholphin.util.mpv.mpvDeviceProfile
import com.github.damontecres.wholphin.util.profile.Codec
import com.github.damontecres.wholphin.util.subtitleMimeTypes
import com.github.damontecres.wholphin.util.supportItemKinds
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.sdk.Jellyfin
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.mediaInfoApi
import org.jellyfin.sdk.api.client.extensions.mediaSegmentsApi
import org.jellyfin.sdk.api.client.extensions.sessionApi
import org.jellyfin.sdk.api.client.extensions.trickplayApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.api.MediaProtocol
import org.jellyfin.sdk.api.client.extensions.videosApi
import org.jellyfin.sdk.api.sockets.subscribe
import org.jellyfin.sdk.model.DeviceInfo
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.MediaSegmentDto
import org.jellyfin.sdk.model.api.MediaSegmentType
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.MediaType
import org.jellyfin.sdk.model.api.PlayMethod
import org.jellyfin.sdk.model.api.PlaybackInfoDto
import org.jellyfin.sdk.model.api.PlaybackInfoResponse
import org.jellyfin.sdk.model.api.PlaystateCommand
import org.jellyfin.sdk.model.api.PlaystateMessage
import org.jellyfin.sdk.model.api.PlaystateRequest
import org.jellyfin.sdk.model.api.TrickplayInfo
import org.jellyfin.sdk.model.api.VideoRange
import org.jellyfin.sdk.model.api.VideoRangeType
import org.jellyfin.sdk.model.extensions.inWholeTicks
import org.jellyfin.sdk.model.extensions.ticks
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import timber.log.Timber
import java.util.Date
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import com.github.damontecres.wholphin.services.download.DownloadRepository
import com.github.damontecres.wholphin.data.download.DownloadedItem
import com.github.damontecres.wholphin.data.download.toBaseItemDto
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.MediaSourceType
import org.jellyfin.sdk.model.api.MediaStreamProtocol
import java.io.File

/**
 * This [ViewModel] is responsible for playing media including moving through playlists (including next up episodes)
 */
@HiltViewModel(assistedFactory = PlaybackViewModel.Factory::class)
@OptIn(markerClass = [UnstableApi::class])
class PlaybackViewModel
    @AssistedInject
    constructor(
        @param:ApplicationContext internal val context: Context,
        internal val api: ApiClient,
        private val jellyfin: Jellyfin,
        val navigationManager: NavigationManager,
        private val playlistCreator: PlaylistCreator,
        private val itemPlaybackDao: ItemPlaybackDao,
        internal val serverRepository: ServerRepository,
        internal val itemPlaybackRepository: ItemPlaybackRepository,
        private val playerFactory: PlayerFactory,
        private val datePlayedService: DatePlayedService,
        private val deviceInfo: DeviceInfo,
        private val deviceProfileService: DeviceProfileService,
        private val refreshRateService: RefreshRateService,
        val streamChoiceService: StreamChoiceService,
        private val userPreferencesService: UserPreferencesService,
        private val imageUrlService: ImageUrlService,
        private val screensaverService: ScreensaverService,
        private val musicService: MusicService,
        private val downloadRepository: DownloadRepository,
        @Assisted private val destination: Destination,
    ) : ViewModel(),
        Player.Listener,
        AnalyticsListener {
        @AssistedFactory
        interface Factory {
            fun create(destination: Destination): PlaybackViewModel
        }

        val currentPlayer = MutableStateFlow<PlayerInstance?>(null)

        internal lateinit var player: Player

        private var mediaSession: MediaSession? = null

        // Mutex & Job for changing playlist index
        private val playlistMutex = Mutex()
        private var playlistJob: Job? = null

        // Escalating "Finding source…" ticker while a debrid source resolves (server-side during
        // getPostedPlaybackInfo, then the quick client resolve). Cancelled on success/error.
        private var loadStatusTicker: Job? = null

        // Last phase jf-resolve reported for the resolve in flight. Kept so a failure can be
        // explained in the server's own words instead of a Jellyfin error code.
        private var lastResolveProgress: ResolveProgress? = null

        // Per-item position watcher (driven off the PLAYER's real duration, since debrid .strm has null
        // Jellyfin runtime): pre-warms the next episode ~PRELOAD_LEAD_MS before the end and drives the
        // Next Up card for DURING_CREDITS (which is outro-segment based and never fires for debrid).
        private var positionWatchJob: Job? = null
        private var prewarmJob: Job? = null
        private var prewarmedNext: PrewarmedUrl? = null

        // Offline playback: set while the current item plays from a downloaded file. Server calls
        // (playback info, segments, progress reports) are skipped and position is kept locally.
        private var offlineDownload: DownloadedItem? = null
        private var offlinePositionJob: Job? = null
        private var offlineOnly: Boolean = false

        // Media sources the background probe returned, keyed by item + source id. The probe
        // bypass (see changeStreams) starts playback from the item's STATIC source, which on a
        // never-probed .strm carries an empty mediaStreams list; the real getPostedPlaybackInfo
        // lands seconds later. Keeping its source here lets a later changeStreams on the same
        // item (an audio switch, a server-index subtitle switch) start from a source whose
        // stream indexes actually exist. Without it the index lookup returns NOT_FOUND and we
        // fall back to transcoding a remote debrid file, which never gets going at all.
        private val probedSources = ConcurrentHashMap<String, MediaSourceInfo>()

        // Subtitle streams the background probe reported while the player had not yet said
        // whether it has embedded text tracks of its own. Applied by onTracksChanged only if it
        // turns out to have none (externally delivered subtitles). Never applied over the
        // synthesised menu.
        private var pendingProbeSubtitleStreams: List<SimpleMediaStream>? = null

        val controllerViewState =
            ControllerViewState(
                AppPreference.ControllerTimeout.defaultValue,
                true,
            )

        private val _state = MutableStateFlow(PlaybackState())
        val state: StateFlow<PlaybackState> = _state

        internal lateinit var preferences: UserPreferences
        internal lateinit var itemId: UUID
        internal lateinit var currentItem: PlaylistItem
        internal var forceTranscoding: Boolean = false
        private var activityListener: TrackActivityPlaybackListener? = null
        private var trackChangeListener: TracksChangedListener? = null
        private val jobs = mutableListOf<Job>()
        private var subscribeJob: Job? = null

        private val isPlaylist = destination is Destination.PlaybackList

        val subtitleSearchState = MutableStateFlow(SubtitleSearchState())

        val currentUserDto = serverRepository.currentUserDtoFlow

        @VisibleForTesting
        val initJob: Job

        init {
            initJob =
                viewModelScope.launchIO {
                    addCloseable {
                        screensaverService.keepScreenOn(false)
                        disconnectPlayer()
                    }
                    init()
                }
        }

        private fun disconnectPlayer() {
            if (this@PlaybackViewModel::player.isInitialized) {
                flushOfflinePlaystate()
                player.removeListener(this@PlaybackViewModel)
                (player as? ExoPlayer)?.removeAnalyticsListener(this@PlaybackViewModel)

                this@PlaybackViewModel.activityListener?.let {
                    it.release()
                    player.removeListener(it)
                }
                this@PlaybackViewModel.trackChangeListener?.let {
                    player.removeListener(it)
                }
                player.release()
                mediaSession?.release()
            }
            jobs.forEach { it.cancel() }
        }

        private suspend fun createPlayer(
            isHdr: Boolean,
            is4k: Boolean,
        ) {
            val softwareDecoding =
                !preferences.appPreferences.playbackPreferences.mpvOptions.enableHardwareDecoding
            val requestBackend =
                (destination as? Destination.Playback)?.backend
                    ?: preferences.appPreferences.playbackPreferences.playerBackend
            val playerBackend =
                when (requestBackend) {
                    PlayerBackend.UNRECOGNIZED,
                    PlayerBackend.EXO_PLAYER,
                    -> PlayerBackend.EXO_PLAYER

                    PlayerBackend.MPV -> PlayerBackend.MPV

                    PlayerBackend.PREFER_MPV -> if (isHdr || (is4k && softwareDecoding)) PlayerBackend.EXO_PLAYER else PlayerBackend.MPV

                    PlayerBackend.EXTERNAL_PLAYER -> throw IllegalStateException("Cannot use this for external playback")
                }

            Timber.d("Selected backend: %s", playerBackend)
            if (currentPlayer.value?.backend != playerBackend) {
                Timber.i("Switching player backend to %s", playerBackend)
                withContext(WholphinDispatchers.Main) {
                    disconnectPlayer()
                }

                val playerCreation =
                    playerFactory.createVideoPlayer(
                        playerBackend,
                        preferences.appPreferences,
                    )
                this.player = playerCreation.player
                currentPlayer.update {
                    PlayerInstance(playerCreation.player, playerBackend, playerCreation.assHandler)
                }
                configurePlayer()
            }
        }

        private fun configurePlayer() {
            player.addListener(this)
            (player as? ExoPlayer)?.addAnalyticsListener(this)
            subscribeToWebSocket()
            jobs.add(listenForTranscodeReason())
            val sessionPlayer =
                MediaSessionPlayer(
                    player,
                    preferences.appPreferences.playbackPreferences,
                )
            mediaSession = playerFactory.createMediaSession(sessionPlayer)
        }

        /**
         * Initialize from the UI to start playback
         */
        private suspend fun init() {
            musicService.stop()
            this.preferences = userPreferencesService.getCurrent()
            val maxBitrate =
                preferences.appPreferences.playbackPreferences.maxBitrate
                    .takeIf { it > 0 } ?: AppPreference.DEFAULT_BITRATE
            _state.update {
                it.copy(
                    nextUp = null,
                    maxBitrate = maxBitrate,
                )
            }
            if (preferences.appPreferences.playbackPreferences.refreshRateSwitching) {
                addCloseable { refreshRateService.resetRefreshRate() }
            }
            controllerViewState.hideMilliseconds =
                preferences.appPreferences.playbackPreferences.controllerTimeoutMs
            this.forceTranscoding =
                (destination as? Destination.Playback)?.forceTranscoding ?: false
            val positionMs: Long
            val forceTranscoding: Boolean

            val itemId =
                when (val d = destination) {
                    is Destination.Playback -> {
                        positionMs = d.positionMs
                        forceTranscoding = d.forceTranscoding
                        d.itemId
                    }

                    is Destination.PlaybackList -> {
                        positionMs = 0
                        forceTranscoding = false
                        d.itemId
                    }

                    else -> {
                        throw IllegalArgumentException("Destination not supported: $destination")
                    }
                }
            this.itemId = itemId
            val offlineRow = downloadRepository.getPlayable(itemId)
            val queriedItem =
                if (offlineRow != null && !downloadRepository.isOnline()) {
                    Timber.i("No network; playing %s from the downloaded copy without asking the server", itemId)
                    offlineOnly = true
                    offlineRow.toBaseItemDto()
                } else try {
                    api.userLibraryApi.getItem(itemId).content
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    // No server (phone offline) but we have the file: build the item from the download row.
                    if (offlineRow == null) throw ex
                    Timber.w(ex, "Server unreachable; playing %s from the downloaded copy", itemId)
                    offlineOnly = true
                    offlineRow.toBaseItemDto()
                }
            val playlistItem =
                if (queriedItem.type.playable) {
                    PlaylistItem.Media(BaseItem(queriedItem, false))
                } else {
                    val playlistResult =
                        if (destination is Destination.PlaybackList) {
                            playlistCreator.createFrom(
                                item = queriedItem,
                                startIndex = destination.startIndex ?: 0,
                                sortAndDirection = destination.sortAndDirection,
                                shuffled = destination.shuffle,
                                recursive = destination.recursive,
                                filter = destination.filter,
                            )
                        } else {
                            val shuffled =
                                if (destination is Destination.Playback) {
                                    destination.shuffle
                                } else {
                                    false
                                }
                            // Try to create a playlist
                            playlistCreator.createFrom(
                                item = queriedItem,
                                recursive = true,
                                shuffled = shuffled,
                            )
                        }
                    when (val r = playlistResult) {
                        is PlaylistCreationResult.Error -> {
                            _state.update { it.copy(loading = LoadingState.Error(r.message, r.ex)) }
                            return
                        }

                        is PlaylistCreationResult.Success -> {
                            if (r.playlist.items.isEmpty()) {
                                showToast(context, "Playlist is empty", Toast.LENGTH_SHORT)
                                navigationManager.goBack()
                                return
                            }
                            _state.update {
                                it.copy(playlist = r.playlist)
                            }
                            r.playlist.items.first()
                        }
                    }
                }

            viewModelScope.launch(ExceptionHandler()) { controllerViewState.observe() }

            val intros =
                // If not resuming playback & cinema mode is enabled, get potential intros
                if (!offlineOnly && positionMs == 0L && preferences.appPreferences.playbackPreferences.cinemaMode) {
                    api.userLibraryApi
                        .getIntros(
                            itemId = playlistItem.id,
                            userId = serverRepository.currentUser?.id,
                        ).content.items
                        .map {
                            PlaylistItem.Intro(BaseItem(it))
                        }
                } else {
                    emptyList()
                }
            val firstItem =
                if (intros.isNotEmpty()) {
                    Timber.v("Got %s intros", intros.size)
                    _state.update {
                        it.copy(playlist = Playlist(intros + it.playlist.items))
                    }
                    intros.first()
                } else {
                    playlistItem
                }

            val played =
                play(
                    firstItem,
                    positionMs,
                    forceTranscoding,
                )
            if (!played) {
                playNextUp()
            }

            if (!isPlaylist && offlineDownload != null) {
                // Played from a download: the queue is the other downloaded episodes of this show in
                // (season, episode) order, so "next up" auto-advances across gaps and stops at the end.
                buildOfflinePlaylist(offlineDownload!!)
            } else if (!isPlaylist && !offlineOnly) {
                val result = playlistCreator.createFrom(queriedItem)
                if (result is PlaylistCreationResult.Success && result.playlist.items.isNotEmpty()) {
                    _state.update {
                        it.copy(
                            playlist = Playlist(it.playlist.items + result.playlist.items),
                        )
                    }
                }
            }
        }

        internal fun updateCurrentPlayback(block: (CurrentPlayback?) -> CurrentPlayback?) {
            _state.update {
                it.copy(currentPlayback = block.invoke(it.currentPlayback))
            }
        }

        /**
         * Play an item
         *
         * @param currentItem the item to play
         * @param positionMs the starting playback position in milliseconds
         * @param itemPlayback the parameters for playback such chosen subtitle or audio streams
         * @param forceTranscoding whether the user has requested to force playback via transcoding
         */
        private suspend fun play(
            playlistItem: PlaylistItem,
            positionMs: Long,
            forceTranscoding: Boolean = this.forceTranscoding,
        ): Boolean =
            withContext(WholphinDispatchers.IO) {
                val item =
                    when (playlistItem) {
                        is PlaylistItem.Intro -> playlistItem.item
                        is PlaylistItem.Media -> playlistItem.item
                    }

                Timber.i("Playing ${item.id}")

                // Stop the outgoing playback BEFORE the (possibly slow) stream lookup.
                // A player left running here plays the old file to its end and fires
                // STATE_ENDED against the already-advanced playlist index, which pops
                // the Next Up card for the wrong episode (double play-next) and keeps
                // the old audio running under the next episode loading screen.
                if (currentPlayer.value != null) {
                    withContext(WholphinDispatchers.Main) { player.stop() }
                }

                // New item, so we can clear the media segment tracker & subtitle cues
                resetSegmentState()
                _state.update { it.copy(subtitleCues = emptyList()) }

                viewModelScope.launchIO {
                    // Starting playback, so want to invalidate the last played timestamp for this item
                    datePlayedService.invalidate(item)
                }

                if (item.type !in supportItemKinds) {
                    showToast(
                        context,
                        "Unsupported type '${item.type}', skipping...",
                        Toast.LENGTH_SHORT,
                    )
                    return@withContext false
                }
                this@PlaybackViewModel.currentItem = playlistItem
                this@PlaybackViewModel.itemId = item.id
                pendingProbeSubtitleStreams = null

                // Previous item may have been offline: push its position out before moving on.
                withContext(WholphinDispatchers.Main) { flushOfflinePlaystate() }
                // Downloaded copy on this device? Play the file; no server round-trips.
                downloadRepository.getPlayable(item.id)?.let { offline ->
                    return@withContext playOffline(item, offline, positionMs)
                }

                val isLiveTv = item.type == BaseItemKind.TV_CHANNEL
                val base = item.data

                // Use the provided playback parameters or else check if the database has some
                val itemPlayback =
                    serverRepository.currentUser?.let { user ->
                        itemPlaybackDao.getItem(user, base.id)?.let {
                            Timber.v("Fetched itemPlayback from DB: %s", it)
                            if (it.sourceId != null) {
                                it
                            } else {
                                null
                            }
                        }
                    }
                val mediaSource =
                    if (!isLiveTv) {
                        streamChoiceService.chooseSource(base, itemPlayback)
                    } else {
                        null
                    }

                val audioStc =
                    streamChoiceService.getSeriesTrackChoices(
                        base,
                        SeriesTrackChoiceType.AUDIO,
                    )
                val subtitleStc =
                    streamChoiceService.getSeriesTrackChoices(
                        base,
                        SeriesTrackChoiceType.SUBTITLE,
                    )

                if (mediaSource == null && !isLiveTv) {
                    showToast(
                        context,
                        "Item has no media sources, skipping...",
                        Toast.LENGTH_SHORT,
                    )
                    return@withContext false
                }

                val videoStream =
                    mediaSource
                        ?.mediaStreams
                        ?.firstOrNull { it.type == MediaStreamType.VIDEO }
                        ?.let {
                            val isHdr =
                                it.videoRange == VideoRange.HDR ||
                                    (it.videoRangeType != VideoRangeType.SDR && it.videoRangeType != VideoRangeType.UNKNOWN)
                            // Often times 4k movies have a wider aspect ratio so the height is lower even though the width is still 3840
                            val is4k = (it.width ?: 0) > 2560 || (it.height ?: 0) > 1440
                            SimpleVideoStream(it.index, isHdr, is4k)
                        }

                // Create the correct player for the media
                createPlayer(videoStream?.hdr == true, videoStream?.is4k == true)

                val subtitleStreams = mediaSource?.let { getSubtitleStreams(mediaSource) }.orEmpty()
                val audioStreams = mediaSource?.let { getAudioStreams(mediaSource) }.orEmpty()
                android.util.Log.i(
                    "WholphinSUB",
                    "menu-source id=${mediaSource?.id} protocol=${mediaSource?.protocol} totalStreams=${mediaSource?.mediaStreams?.size} subMenu=${subtitleStreams.size}",
                )
                mediaSource?.mediaStreams
                    ?.filter { it.type == MediaStreamType.SUBTITLE }
                    ?.forEach {
                        android.util.Log.i(
                            "WholphinSUB",
                            "  src-sub idx=${it.index} lang=${it.language} codec=${it.codec} delivery=${it.deliveryMethod} external=${it.isExternal}",
                        )
                    }
                val audioResult =
                    mediaSource?.let {
                        streamChoiceService
                            .chooseAudioStream(
                                source = mediaSource,
                                item = base,
                                itemPlayback = itemPlayback,
                                stc = audioStc,
                                prefs = preferences,
                            )
                    }
                val audioIndex = audioResult?.stream?.index

                val subtitleIndex =
                    mediaSource?.let {
                        streamChoiceService
                            .chooseSubtitleStream(
                                item = base,
                                source = mediaSource,
                                audioStream = audioResult?.stream,
                                itemPlayback = itemPlayback,
                                stc = subtitleStc,
                                prefs = preferences,
                            )?.stream
                            ?.index
                    }
                Timber.d(
                    "Selected mediaSource=%s, audioIndex=%s, subtitleIndex=%s",
                    mediaSource?.id,
                    audioIndex,
                    subtitleIndex,
                )

                val trickPlayInfo =
                    mediaSource?.id?.let { sourceId ->
                        item.data.trickplay
                            ?.get(sourceId)
                            ?.values
                            ?.firstOrNull()
                    }

                trickPlayInfo?.let { trickplayInfo ->
                    mediaSource.runTimeTicks?.ticks?.let { duration ->
                        viewModelScope.launchIO {
                            prefetchTrickplay(
                                duration,
                                trickplayInfo,
                                mediaSource.id?.toUUIDOrNull(),
                            )
                        }
                    }
                }

                val chapters = Chapter.fromDto(base)
                _state.update {
                    it.copy(
                        currentItemPlayback = itemPlayback,
                        currentPlayback = null,
                    )
                }
                updateCurrentMedia {
                    CurrentMediaInfo(
                        sourceId = mediaSource?.id,
                        videoStream = videoStream,
                        audioStreams = audioStreams,
                        subtitleStreams = subtitleStreams,
                        chapters = chapters,
                        trickPlayInfo = trickPlayInfo,
                    )
                }
                withContext(WholphinDispatchers.Main) {
                    changeStreams(
                        item = item,
                        audioIndex = audioIndex,
                        subtitleIndex = subtitleIndex,
                        positionMs = if (positionMs > 0) positionMs else C.TIME_UNSET,
                        sourceId = mediaSource?.id,
                        enableDirectPlay = !forceTranscoding,
                        enableDirectStream = !forceTranscoding,
                    )
                    player.prepare()
                    player.play()
                }
                listenForSegments(item.id, mediaSource?.path)
                watchPlaybackPosition()
                return@withContext true
            }

        /**
         * Per-item position watcher (started in [play]). Works off the PLAYER's real duration because
         * debrid .strm items have a null Jellyfin runtime, so anything keyed on server runtime never
         * fires. Two jobs:
         *  - ~[PRELOAD_LEAD_MS] before the end, pre-warm the next item's debrid link (also warms
         *    jf-resolve's server cache so the next getPostedPlaybackInfo is fast — no 30s wait).
         *  - for DURING_CREDITS, show the Next Up card in the last [NEXTUP_TAIL_MS]. The normal
         *    DURING_CREDITS path is outro-media-segment based, and debrid content has no segments.
         */
        private fun watchPlaybackPosition() {
            positionWatchJob?.cancel()
            positionWatchJob =
                viewModelScope.launchDefault {
                    var prewarmTriggered = false
                    while (isActive) {
                        delay(1_000L)
                        val (durationMs, positionMs) =
                            withContext(WholphinDispatchers.Main) {
                                player.duration to player.currentPosition
                            }
                        if (durationMs <= 0L || durationMs == C.TIME_UNSET) continue
                        val remainingMs = durationMs - positionMs
                        if (remainingMs <= 0L) continue

                        // Pre-warm the next episode once, ~PRELOAD_LEAD_MS before the end.
                        if (!prewarmTriggered && remainingMs <= PRELOAD_LEAD_MS) {
                            prewarmTriggered = true
                            (state.value.nextItem() as? PlaylistItem.Media)?.let { next ->
                                prewarmNext(next.item.id)
                            }
                        }

                        // (Next Up during credits is handled by the outro media segment + the existing
                        // DURING_CREDITS logic, not a fixed time tail.)
                    }
                }
        }

        // ------------------------------------------------------------------------------------
        // Offline playback (downloaded files)
        // ------------------------------------------------------------------------------------

        /**
         * Play [item] from its downloaded file. Mirrors the tail of [changeStreams] but with a
         * file:// URI and no Jellyfin playback-info, segment or progress calls.
         */
        private suspend fun playOffline(
            item: BaseItem,
            download: DownloadedItem,
            positionMs: Long,
        ): Boolean {
            val file = File(download.filePath!!)
            Timber.i("Playing %s offline from %s (%d bytes)", item.id, file.absolutePath, file.length())
            createPlayer(isHdr = false, is4k = false)
            val source = item.data.mediaSources?.firstOrNull() ?: offlineMediaSource(download)
            val mediaItem =
                MediaItem
                    .Builder()
                    .setMediaId(item.id.toString())
                    .setMediaMetadata(item.toMediaMetadata(download.imageUrl))
                    .setUri(android.net.Uri.fromFile(file))
                    .build()
            val playback =
                CurrentPlayback(
                    item = item,
                    tracks = listOf(),
                    backend = currentPlayer.value!!.backend,
                    playMethod = PlayMethod.DIRECT_PLAY,
                    playSessionId = null,
                    liveStreamId = null,
                    mediaSourceInfo = source,
                )
            _state.update { it.copy(currentItemPlayback = null, currentPlayback = null) }
            updateCurrentMedia {
                CurrentMediaInfo.EMPTY.copy(sourceId = source.id, chapters = Chapter.fromDto(item.data))
            }
            offlineDownload = download
            val startMs =
                when {
                    positionMs > 0L -> positionMs
                    download.lastPositionMs > 0L && !download.playedToCompletion -> download.lastPositionMs
                    else -> C.TIME_UNSET
                }
            withContext(WholphinDispatchers.Main) {
                this@PlaybackViewModel.activityListener?.let {
                    it.release()
                    player.removeListener(it)
                }
                this@PlaybackViewModel.activityListener = null
                trackChangeListener?.let { player.removeListener(it) }
                trackChangeListener = null
                loadStatusTicker?.cancel()
                _state.update {
                    it.copy(loading = LoadingState.Success, statusMessage = null, currentPlayback = playback)
                }
                player.setMediaItem(mediaItem, startMs)
                player.prepare()
                player.play()
            }
            startOfflinePositionWatch(download)
            watchPlaybackPosition()
            return true
        }

        /** Every few seconds, remember where we are in the downloaded file. */
        private fun startOfflinePositionWatch(download: DownloadedItem) {
            offlinePositionJob?.cancel()
            offlinePositionJob =
                viewModelScope.launchDefault {
                    while (isActive) {
                        delay(5_000L)
                        val (positionMs, durationMs, playing) =
                            withContext(WholphinDispatchers.Main) {
                                Triple(player.currentPosition, player.duration, player.isPlaying)
                            }
                        if (!playing) continue
                        val played = durationMs > 0L && durationMs != C.TIME_UNSET && positionMs >= durationMs * 0.9
                        runCatching { downloadRepository.savePosition(download.itemId, positionMs, played) }
                    }
                }
        }

        /**
         * Queue of downloaded episodes of the same show as [current], in (season, episode) order,
         * positioned at [current]. Movies get a one-item queue.
         */
        private suspend fun buildOfflinePlaylist(current: DownloadedItem) {
            val seriesId = current.seriesId ?: return
            val rows = downloadRepository.playableEpisodesOf(seriesId)
            val index = rows.indexOfFirst { it.itemId == current.itemId }
            if (rows.size <= 1 || index < 0) return
            val items = rows.map { PlaylistItem.Media(BaseItem(it.toBaseItemDto(), false, it.displayImage)) }
            Timber.i("offline queue: %d downloaded episodes of %s, starting at %d", items.size, current.seriesName, index)
            _state.update { it.copy(playlist = Playlist(items), playlistIndex = index) }
        }

        /**
         * Record position / watched for an offline item on the download row and the pending playstate
         * queue (pushed to Jellyfin by PlaystateSyncWorker when a network is back). Called on pause,
         * stop, item change and completion. Watched = at or past 90% (same threshold as the rest of
         * the app) or [forcePlayed].
         */
        private fun queueOfflinePlaystate(
            download: DownloadedItem,
            positionMs: Long,
            durationMs: Long,
            forcePlayed: Boolean = false,
            why: String,
        ) {
            val played = forcePlayed || (durationMs > 0L && durationMs != C.TIME_UNSET && positionMs >= durationMs * OFFLINE_WATCHED_FRACTION)
            val user = serverRepository.currentUser
            Timber.i("offline playstate (%s) %s pos=%d/%d played=%s", why, download.itemId, positionMs, durationMs, played)
            downloadRepository.queuePlaystateAsync(
                itemId = download.itemId,
                positionMs = if (played) 0L else positionMs,
                played = played,
                serverId = user?.serverId?.toString(),
                userId = user?.id?.toString(),
            )
        }

        /**
         * Final position/watched flag for an offline item. Must be called on the main thread (reads
         * the player).
         */
        private fun flushOfflinePlaystate() {
            val download = offlineDownload ?: return
            offlineDownload = null
            offlinePositionJob?.cancel()
            offlinePositionJob = null
            if (!this@PlaybackViewModel::player.isInitialized) return
            val (positionMs, durationMs) =
                runCatching { player.currentPosition to player.duration }.getOrDefault(0L to C.TIME_UNSET)
            queueOfflinePlaystate(download, positionMs, durationMs, why = "stop")
        }

        private fun offlineMediaSource(download: DownloadedItem): MediaSourceInfo =
            MediaSourceInfo(
                protocol = MediaProtocol.FILE,
                id = download.itemId.toString(),
                path = download.filePath,
                name = download.title,
                container = download.filePath?.substringAfterLast('.', "mkv"),
                runTimeTicks = download.runTimeTicks,
                type = MediaSourceType.DEFAULT,
                isRemote = false,
                readAtNativeFramerate = false,
                ignoreDts = false,
                ignoreIndex = false,
                genPtsInput = false,
                supportsTranscoding = false,
                supportsDirectStream = false,
                supportsDirectPlay = true,
                isInfiniteStream = false,
                requiresOpening = false,
                requiresClosing = false,
                requiresLooping = false,
                supportsProbing = false,
                transcodingSubProtocol = MediaStreamProtocol.HTTP,
                hasSegments = false,
            )

        /**
         * Resolve the jf-resolve resolver path for [itemId] (mirrors source selection) or null if it
         * isn't a debrid/.strm source worth pre-warming (local media resolves instantly).
         */
        private suspend fun resolverPathFor(itemId: UUID): String? {
            val item = BaseItem(api.userLibraryApi.getItem(itemId).content)
            val playbackConfig =
                serverRepository.currentUser?.let { user ->
                    itemPlaybackDao.getItem(user, itemId)?.let { if (it.sourceId != null) it else null }
                }
            val mediaSource = streamChoiceService.chooseSource(item.data, playbackConfig) ?: return null
            val path = mediaSource.path
            return if (mediaSource.protocol == MediaProtocol.HTTP && path.isJfResolvePath()) path else null
        }

        /** Background pre-warm of [nextItemId]'s debrid link; stashes it and warms jf-resolve's cache. */
        private fun prewarmNext(nextItemId: UUID) {
            prewarmJob?.cancel()
            prewarmJob =
                viewModelScope.launchDefault {
                    val path = runCatching { resolverPathFor(nextItemId) }.getOrNull()
                    if (path == null) {
                        Timber.v("prewarm skip (not a resolver item) next=%s", nextItemId)
                        return@launchDefault
                    }
                    Timber.i("prewarm START next=%s", nextItemId)
                    when (val r = resolveDebridDirectUrl(path)) {
                        is StrmResolveResult.Success -> {
                            prewarmedNext = PrewarmedUrl(nextItemId, r.url, System.currentTimeMillis())
                            Timber.i("prewarm READY next=%s", nextItemId)
                        }

                        is StrmResolveResult.Error ->
                            Timber.i("prewarm miss next=%s code=%d %s", nextItemId, r.code, r.reason)
                    }
                    // Also warm intro/credits detection for the next episode so its segments are cached
                    // in jf-resolve before it plays (this episode acts as the fingerprint reference).
                    triggerJfResolveSegments(path)
                }
        }

        /** One-shot fetch of a fresh pre-warmed URL for [itemId], or null if absent/stale. */
        private fun consumePrewarm(itemId: UUID): String? {
            val p = prewarmedNext ?: return null
            prewarmedNext = null
            return if (p.itemId == itemId && System.currentTimeMillis() - p.atMs < PREWARM_TTL_MS) p.url else null
        }

        /**
         * Drive the loading page's status line while a debrid resolve is in flight.
         *
         * Asks jf-resolve what it is ACTUALLY doing — library lookup, source search, "checking
         * source 3 of 9", subtitle hunt — and shows that, so the line distinguishes working from
         * wedged. The old timer-driven ladder stays as the fallback for an older jf-resolve, a
         * switched-off `resolve_progress_enabled`, or an unreachable resolver.
         *
         * Caller cancels the returned Job when the resolve completes.
         */
        private fun startResolveStatusTicker(itemId: UUID): Job =
            viewModelScope.launchDefault {
                lastResolveProgress = null
                // resolverPathFor() is a Jellyfin getItem, and Jellyfin may be busy probing this
                // very .strm — so it is never allowed to hold up the status line.
                val progressUrl =
                    progressUrlFor(
                        withTimeoutOrNull(PROGRESS_PATH_LOOKUP_TIMEOUT_MS) {
                            runCatching { resolverPathFor(itemId) }.getOrNull()
                        },
                    )
                val startedAt = System.currentTimeMillis()
                var live = progressUrl != null
                var misses = 0

                while (isActive) {
                    var showedLive = false
                    if (live && progressUrl != null) {
                        val progress = fetchResolveProgress(progressUrl)
                        when {
                            progress == null -> {
                                // A server without this endpoint never answers usefully. Give up
                                // after a few tries instead of polling it for the whole resolve.
                                if (++misses >= PROGRESS_UNSUPPORTED_STRIKES) {
                                    Timber.i("jf-resolve progress unavailable — using timed status text")
                                    live = false
                                }
                            }

                            progress.isDisabled -> live = false

                            progress.hasMessage -> {
                                misses = 0
                                lastResolveProgress = progress
                                _state.update { it.copy(statusMessage = decorateResolveProgress(progress)) }
                                showedLive = true
                            }

                            // Known server, nothing to report yet: the resolve may not have reached
                            // jf-resolve (Jellyfin probes the .strm first). Not a miss.
                            else -> misses = 0
                        }
                    }
                    if (!showedLive) {
                        _state.update {
                            it.copy(statusMessage = timedResolveStatus(System.currentTimeMillis() - startedAt))
                        }
                    }
                    delay(PROGRESS_POLL_INTERVAL_MS)
                }
            }

        /**
         * Add a running count to a phase that has sat still for a while. The debrid library lookup
         * alone runs 13-18s on a cold play; without this the line looks frozen exactly when the
         * user is deciding whether to give up.
         */
        private fun decorateResolveProgress(progress: ResolveProgress): String =
            if (progress.updatedMsAgo >= PROGRESS_STALE_PHASE_MS) {
                "${progress.message} (${progress.elapsedMs / 1000}s)"
            } else {
                progress.message
            }

        /** The original timer-driven ladder, kept as the fallback when live progress isn't available. */
        private fun timedResolveStatus(elapsedMs: Long): String =
            when {
                elapsedMs < 8_000 -> "Finding source…"
                elapsedMs < 25_000 -> "Still searching — checking providers…"
                else -> "Source provider slow to respond…"
            }

        /**
         * Ask Jellyfin for playback info, with a timeout big enough for a cold debrid resolve.
         *
         * A debrid `.strm` has no cached media info, so Jellyfin ffprobes it *inside* this call —
         * and that probe blocks on jf-resolve's candidate walk. Encanto on 2026-09-20 took 53s
         * (41s walk + 8s probe). The shared [api] client uses the SDK default request timeout of
         * 30 seconds, so the socket died 23s before the answer arrived. Only THIS call gets the
         * long budget; every other request keeps the short default so a dead server still fails
         * fast.
         *
         * Retried once, because after a timeout Jellyfin has usually finished its probe and
         * cached the media info — the second attempt then returns almost immediately.
         */
        private suspend fun requestPlaybackInfo(
            itemId: UUID,
            body: PlaybackInfoDto,
        ): PlaybackInfoResponse {
            val patientApi =
                jellyfin.createApi(
                    baseUrl = api.baseUrl,
                    accessToken = api.accessToken,
                    httpClientOptions =
                        api.httpClientOptions.copy(
                            requestTimeout = PLAYBACK_INFO_TIMEOUT,
                            socketTimeout = PLAYBACK_INFO_TIMEOUT,
                        ),
                )
            var lastError: Exception? = null
            repeat(PLAYBACK_INFO_ATTEMPTS) { attempt ->
                try {
                    val response by patientApi.mediaInfoApi.getPostedPlaybackInfo(itemId, body)
                    return response
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    lastError = ex
                    Timber.w(
                        ex,
                        "PostedPlaybackInfo attempt %d/%d failed for %s",
                        attempt + 1,
                        PLAYBACK_INFO_ATTEMPTS,
                        itemId,
                    )
                }
            }
            throw lastError ?: IllegalStateException("PostedPlaybackInfo failed for $itemId")
        }

        /**
         * Change which streams (ie audio or subtitle) are active
         */
        @OptIn(UnstableApi::class)
        internal suspend fun changeStreams(
            item: BaseItem,
            sourceId: String?,
            audioIndex: Int?,
            subtitleIndex: Int?,
            positionMs: Long = 0,
            enableDirectPlay: Boolean = !this.forceTranscoding,
            enableDirectStream: Boolean = !this.forceTranscoding,
            maxBitrate: Long = this.state.value.maxBitrate,
        ): Unit =
            withContext(WholphinDispatchers.IO) {
                val itemId = item.id

                trackChangeListener?.let { onMain { player.removeListener(it) } }
                trackChangeListener = null

                state.value.currentPlayback?.let { currentPlayback ->
                    if (currentPlayback.item.id == item.id &&
                        currentPlayback.playMethod == PlayMethod.DIRECT_PLAY &&
                        enableDirectPlay &&
                        state.value.maxBitrate == maxBitrate
                    ) {
                        val wasSuccessful =
                            changeStreamsDirectPlay(
                                currentPlayback = currentPlayback,
                                audioIndex = audioIndex,
                                subtitleIndex = subtitleIndex,
                            )
                        if (wasSuccessful) return@withContext
                    }
                }

                offlineDownload?.takeIf { it.itemId == item.id }?.let {
                    // Offline file: nothing to ask the server for (track changes that need a
                    // restart/transcode are not available without a network).
                    Timber.w("changeStreams skipped: %s is playing from the downloaded copy", item.id)
                    return@withContext
                }

                Timber.i(
                    "changeStreams (%s): audioIndex=%s, subtitleIndex=%s, enableDirectPlay=%s, enableDirectStream=%s, positionMs=%s, maxBitrate=%s",
                    itemId,
                    audioIndex,
                    subtitleIndex,
                    enableDirectPlay,
                    enableDirectStream,
                    positionMs,
                    maxBitrate,
                )
                _state.update { it.copy(maxBitrate = maxBitrate) }

                // A debrid .strm is resolved server-side during getPostedPlaybackInfo below and that can
                // take many seconds (jf-resolve candidate walk + validation). Show the "Finding source…"
                // page with escalating status for that whole wait — not just the quick client resolve
                // after it. Cancelled once we reach the player (or on error).
                loadStatusTicker?.cancel()
                _state.update { it.copy(loading = LoadingState.Loading, statusMessage = "Finding source…") }
                loadStatusTicker = startResolveStatusTicker(itemId)

                val playbackInfoDto =
                    PlaybackInfoDto(
                        startTimeTicks = null,
                        deviceProfile =
                            if (currentPlayer.value!!.backend == PlayerBackend.EXO_PLAYER) {
                                deviceProfileService.getOrCreateDeviceProfile(
                                    preferences.appPreferences,
                                    serverRepository.currentServer?.serverVersion,
                                )
                            } else {
                                mpvDeviceProfile
                            },
                        maxAudioChannels = null,
                        audioStreamIndex = audioIndex,
                        subtitleStreamIndex = subtitleIndex,
                        mediaSourceId = sourceId,
                        alwaysBurnInSubtitleWhenTranscoding = false,
                        maxStreamingBitrate = maxBitrate.toInt(),
                        enableDirectPlay = enableDirectPlay,
                        enableDirectStream = enableDirectStream,
                        allowVideoStreamCopy = enableDirectStream,
                        allowAudioStreamCopy = enableDirectStream,
                        enableTranscoding = true,
                        autoOpenLiveStream = true,
                    )

                // Probe bypass. Jellyfin force-probes every .strm inside getPostedPlaybackInfo
                // (remote ffprobe of the CDN file, ~10s) and blocks the response on it — stacked on
                // top of the actual stream search for cold plays. For a debrid source the app can
                // do everything itself: synthesise the response from the item static source and let
                // the existing downstream take the pre-warmed URL (auto-advance) or resolve one
                // live under the status ticker (manual/cold play). The real request still runs in
                // the background so Jellyfin metadata stays fresh, and its stream lists backfill
                // our menus when it lands. Never taken on the transcode-fallback re-entry
                // (enableDirectPlay=false).
                val staticBypassSource =
                    if (enableDirectPlay) {
                        item.data.mediaSources
                            ?.firstOrNull { sourceId == null || it.id == sourceId }
                    } else {
                        null
                    }
                // Prefer the source an earlier background probe returned for this exact item +
                // source id: same debrid source, but with its mediaStreams filled in. A source
                // with no streams makes every later index lookup (audio or subtitle) return
                // NOT_FOUND, which drops us into transcoding a remote CDN file.
                val bypassSource =
                    (
                        staticBypassSource
                            ?.id
                            ?.let { probedSources[probeKey(itemId, it)] }
                            ?.takeIf { !it.mediaStreams.isNullOrEmpty() && it.isDebridDirectPlay() }
                            ?: staticBypassSource
                    )?.takeIf { it.isDebridDirectPlay() }
                val bypassResponse =
                    bypassSource?.let { source ->
                        Timber.i(
                            "probe bypass: starting %s without waiting for getPostedPlaybackInfo (streams=%d)",
                            itemId,
                            source.mediaStreams?.size ?: 0,
                        )
                        viewModelScope.launchIO {
                            runCatching { requestPlaybackInfo(itemId, playbackInfoDto) }
                                .onSuccess { hydrateStreamsFromBackgroundProbe(itemId, sourceId, it) }
                        }
                        PlaybackInfoResponse(
                            mediaSources = listOf(source),
                            playSessionId = null,
                            errorCode = null,
                        )
                    }

                val response =
                    bypassResponse ?: try {
                        requestPlaybackInfo(itemId, playbackInfoDto)
                    } catch (ex: CancellationException) {
                        throw ex
                    } catch (ex: Exception) {
                        // Without this catch the exception escaped to the app-wide
                        // CoroutineExceptionHandler, which only writes a log line: the loading
                        // state was never cleared, so the page spun forever and the only way
                        // out was Back + play again. Surface it instead.
                        Timber.e(ex, "PostedPlaybackInfo failed for %s", itemId)
                        loadStatusTicker?.cancel()
                        val resolveFailure = lastResolveProgress?.takeIf { it.isFailed }?.message
                        _state.update {
                            it.copy(
                                loading =
                                    LoadingState.Error(
                                        resolveFailure
                                            ?: "Timed out waiting for the server to find a source",
                                    ),
                                statusMessage = null,
                            )
                        }
                        return@withContext
                    }
                if (response.errorCode != null) {
                    Timber.e("Error in PostedPlaybackInfo: %s", response.errorCode)
                    loadStatusTicker?.cancel()
                    // A Jellyfin error code here usually just means the .strm wouldn't resolve.
                    // If jf-resolve told us why moments ago, say that instead.
                    val resolveFailure = lastResolveProgress?.takeIf { it.isFailed }?.message
                    _state.update {
                        it.copy(
                            loading = LoadingState.Error(resolveFailure ?: response.errorCode?.serialName),
                            statusMessage = null,
                        )
                    }
                    return@withContext
                }
                val source = response.mediaSources.firstOrNull()
                source?.let { source ->
                    val mediaUrl =
                        if (source.supportsDirectPlay) {
                            if (source.isRemote && source.path.isNotNullOrBlank()) {
                                val remotePath = source.path!!
                                if (remotePath.isJfResolvePath()) {
                                    // Debrid .strm: resolve to the direct CDN link in-app (same as the
                                    // external-player path) so ExoPlayer receives a range-capable direct
                                    // URL instead of a resolver URL it cannot follow (cross-protocol 302)
                                    // or a Jellyfin proxy URL that makes the server loop on the redirect.
                                    // The "Finding source…" page + ticker were already started before
                                    // getPostedPlaybackInfo above (that's where the long cold-resolve wait
                                    // is); this client resolve is usually instant (server just cached it).
                                    val prewarmedUrl = consumePrewarm(itemId)
                                    if (prewarmedUrl != null) {
                                        Timber.i("jf-resolve prewarm HIT for %s", itemId)
                                        prewarmedUrl
                                    } else {
                                        when (val resolved = resolveDebridDirectUrl(remotePath)) {
                                            is StrmResolveResult.Success -> {
                                                Timber.i(
                                                    "jf-resolve direct url for %s -> %s",
                                                    source.id,
                                                    resolved.url.take(90),
                                                )
                                                resolved.url
                                            }

                                            is StrmResolveResult.Error -> {
                                            Timber.e(
                                                "jf-resolve failed for %s: code=%d %s",
                                                source.id,
                                                resolved.code,
                                                resolved.reason,
                                            )
                                            loadStatusTicker?.cancel()
                                            _state.update {
                                                it.copy(
                                                    loading =
                                                        LoadingState.Error(
                                                            "Couldn't find a playable source (${resolved.reason})",
                                                        ),
                                                    statusMessage = null,
                                                )
                                            }
                                            return@withContext
                                            }
                                        }
                                    }
                                } else {
                                    Timber.i("Playback is remote for source: %s", source.id)
                                    remotePath
                                }
                            } else {
                                api.videosApi.getVideoStreamUrl(
                                    itemId = itemId,
                                    mediaSourceId = source.id,
                                    liveStreamId = source.liveStreamId,
                                    static = true,
                                    tag = source.eTag,
                                    playSessionId = response.playSessionId,
                                )
                            }
                        } else if (source.supportsDirectStream) {
                            source.transcodingUrl?.let(api::createUrl)
                        } else {
                            source.transcodingUrl?.let(api::createUrl)
                        }
                    if (mediaUrl.isNullOrBlank()) {
                        loadStatusTicker?.cancel()
                        _state.update {
                            it.copy(
                                loading =
                                    LoadingState.Error(
                                        "Unable to get media URL from the server. Do you have permission to view and/or transcode?",
                                    ),
                                statusMessage = null,
                            )
                        }
                        return@withContext
                    }
                    val transcodeType =
                        when {
//                        playerBackend == PlayerBackend.MPV -> PlayMethod.DIRECT_PLAY
                            source.supportsDirectPlay -> PlayMethod.DIRECT_PLAY

                            source.supportsDirectStream -> PlayMethod.DIRECT_STREAM

                            source.supportsTranscoding -> PlayMethod.TRANSCODE

                            else -> throw Exception("No supported playback method")
                        }
                    Timber.i("Playback decision for $itemId: $transcodeType")

                    val externalSubtitleCount = source.externalSubtitlesCount

                    val externalSubtitle =
                        source.findExternalSubtitle(subtitleIndex)?.let {
                            Timber.v("Using externally delivered subtitle tracks %s", subtitleIndex)
                            it.deliveryUrl?.let { deliveryUrl ->
                                var flags = 0
                                if (it.isForced) flags = flags.or(C.SELECTION_FLAG_FORCED)
                                if (it.isDefault) flags = flags.or(C.SELECTION_FLAG_DEFAULT)
                                MediaItem.SubtitleConfiguration
                                    .Builder(
                                        api.createUrl(deliveryUrl).toUri(),
                                    ).setId("e:${it.index}")
                                    .setMimeType(subtitleMimeTypes[it.codec])
                                    .setLanguage(it.language)
                                    .setLabel(it.title)
                                    .setSelectionFlags(flags)
                                    .build()
                            }
                        }

                    Timber.v(
                        "subtitleIndex=$subtitleIndex, externalSubtitleCount=$externalSubtitleCount, externalSubtitle=$externalSubtitle",
                    )

                    val mediaItem =
                        MediaItem
                            .Builder()
                            .setMediaId(itemId.toString())
                            .setMediaMetadata(
                                item.toMediaMetadata(
                                    imageUrlService.getItemImageUrl(
                                        item,
                                        ImageType.PRIMARY,
                                        useSeriesForPrimary = true,
                                    ),
                                ),
                            ).setUri(mediaUrl.toUri())
                            .setSubtitleConfigurations(listOfNotNull(externalSubtitle))
                            .apply {
                                when (source.container) {
                                    Codec.Container.HLS -> setMimeType(MimeTypes.APPLICATION_M3U8)
                                    Codec.Container.DASH -> setMimeType(MimeTypes.APPLICATION_MPD)
                                }
                            }.build()

                    val playback =
                        CurrentPlayback(
                            item = item,
                            tracks = listOf(),
                            backend = currentPlayer.value!!.backend,
                            playMethod = transcodeType,
                            playSessionId = response.playSessionId,
                            liveStreamId = source.liveStreamId,
                            mediaSourceInfo = source,
                            audioIndex = audioIndex ?: TrackIndex.DISABLED,
                            subtitleIndex = subtitleIndex ?: TrackIndex.DISABLED,
                        )

                    preferences.appPreferences.playbackPreferences.let { prefs ->
                        source.mediaStreams
                            ?.firstOrNull { it.type == MediaStreamType.VIDEO }
                            ?.let { stream ->
                                refreshRateService.changeRefreshRate(
                                    stream = stream,
                                    switchRefreshRate = prefs.refreshRateSwitching,
                                    switchResolution = prefs.resolutionSwitching,
                                )
                            }
                    }
                    withContext(WholphinDispatchers.Main) {
                        // TODO, don't need to release & recreate when switching streams
                        this@PlaybackViewModel.activityListener?.let {
                            it.release()
                            player.removeListener(it)
                        }

                        val playbackItemState = PlaybackItemState(playback)
                        val activityListener =
                            TrackActivityPlaybackListener(
                                api = api,
                                player = player,
                                getState = { playbackItemState },
                            )
                        player.addListener(activityListener)
                        this@PlaybackViewModel.activityListener = activityListener

                        loadStatusTicker?.cancel()
                        _state.update {
                            it.copy(
                                loading = LoadingState.Success,
                                statusMessage = null,
                                currentPlayback = playback,
                            )
                        }
                        player.setMediaItem(
                            mediaItem,
                            positionMs,
                        )
                        val onFailure: () -> Unit = {
                            if (player is MpvPlayer && externalSubtitle != null) {
                                // MpvPlayer may change tracks more than once to add external subtitles
                                trackChangeListener?.let { player.addListener(it) }
                            } else {
                                viewModelScope.launchIO {
                                    changeStreams(
                                        item = item,
                                        sourceId = sourceId,
                                        audioIndex = audioIndex,
                                        subtitleIndex = subtitleIndex,
                                        positionMs = positionMs,
                                        enableDirectPlay = false,
                                        enableDirectStream = true,
                                    )
                                }
                            }
                        }
                        val onTracksChangedListener =
                            if (transcodeType == PlayMethod.DIRECT_PLAY && (audioIndex != null || subtitleIndex != null)) {
                                TracksChangedListener(
                                    player = player,
                                    audioIndex = audioIndex,
                                    subtitleIndex = subtitleIndex,
                                    source = source,
                                    onFailure = onFailure,
                                    keepPlayerSubtitles = {
                                        val current = state.value
                                        val keep =
                                            current.currentMediaInfo.synthesisedSubtitles &&
                                                (current.currentPlayback?.subtitleIndex ?: -1) >= 0
                                        if (keep) {
                                            android.util.Log.i(
                                                "WholphinSUB",
                                                "keeping auto-enabled subtitles: server source lists none",
                                            )
                                        }
                                        keep
                                    },
                                )
                            } else if (externalSubtitle != null) {
                                TracksChangedListener(
                                    player = player,
                                    audioIndex = null, // Do not manually activate audio
                                    subtitleIndex = subtitleIndex,
                                    source = source,
                                    onFailure = onFailure,
                                )
                            } else {
                                null
                            }
                        onTracksChangedListener?.let {
                            player.addListener(it)
                            this@PlaybackViewModel.trackChangeListener = it
                        }

                        if (subtitleIndex != null) {
                            viewModelScope.launchIO { loadSubtitleDelay() }
                        }
                    }
                }
            }

        /**
         * If direct playing, can try to switch tracks without playback restarting
         * Except for external subtitles
         */
        @OptIn(UnstableApi::class)
        private suspend fun changeStreamsDirectPlay(
            currentPlayback: CurrentPlayback,
            audioIndex: Int?,
            subtitleIndex: Int?,
        ): Boolean =
            withContext(WholphinDispatchers.IO) {
                Timber.v("changeStreams direct play")

                // TODO Better way to handle unsupported types in general is needed
                // This is a workaround for switching to a non AC3 track when the user wants audio transcoded to AC3
                if (preferences.appPreferences.experimentalPreferences.enabled { preferAc3Surround } && audioIndex != null) {
                    currentPlayback.mediaSourceInfo.mediaStreams
                        .orEmpty()
                        .firstOrNull { it.index == audioIndex }
                        ?.let {
                            if (it.channels.gt(2) && it.codec != Codec.Audio.AC3) {
                                // User wants to transcode audio into AC3
                                return@withContext false
                            }
                        }
                }

                val source = currentPlayback.mediaSourceInfo
                val externalSubtitle = source.findExternalSubtitle(subtitleIndex)

                if (externalSubtitle == null) {
                    val result =
                        withContext(WholphinDispatchers.Main) {
                            TrackSelectionUtils.createTrackSelections(
                                onMain { player.trackSelectionParameters },
                                onMain { player.currentTracks },
                                audioIndex,
                                subtitleIndex,
                                source,
                            )
                        }
                    if (result.bothSelected) {
                        onMain { player.trackSelectionParameters = result.trackSelectionParameters }
                        Timber.d("Changes tracks audio=$audioIndex, subtitle=$subtitleIndex")
                        _state.update {
                            it.copy(
                                currentPlayback =
                                    (it.currentPlayback ?: currentPlayback).copy(
                                        tracks = checkForSupport(onMain { player.currentTracks }),
                                    ),
                            )
                        }
                        loadSubtitleDelay()
                        return@withContext true
                    }
                } else {
                    Timber.v("changeStreams direct play, external subtitle was requested")
                }
                return@withContext false
            }

        fun changeAudioStream(index: Int) {
            viewModelScope.launchIO {
                val currentPlayback = state.value.currentPlayback
                if (currentPlayback != null) {
                    Timber.d("Changing audio track to %s", index)
                    saveTrackSelection(index, MediaStreamType.AUDIO)
                    _state.update {
                        it.copy(
                            currentPlayback = it.currentPlayback?.copy(audioIndex = index),
                        )
                    }

                    // Resolve ONLY_FORCED to actual track based on new audio language
                    val resolvedSubtitleIndex =
                        streamChoiceService.resolveSubtitleIndex(
                            source = currentPlayback.mediaSourceInfo,
                            audioStreamIndex = index,
                            item = currentItem.item.data,
                            subtitleIndex = currentPlayback.subtitleIndex,
                            prefs = preferences,
                        )

                    changeStreams(
                        item = currentItem.item,
                        sourceId = currentPlayback.mediaSourceInfo.id,
                        audioIndex = index,
                        subtitleIndex = resolvedSubtitleIndex,
                        positionMs = onMain { player.currentPosition },
                        enableDirectPlay = true,
                    )
                } else {
                    Timber.w("Trying to change audio, but currentPlayback is null")
                }
            }
        }

        fun changeSubtitleStream(index: Int): Job =
            viewModelScope.launchIO {
                val currentPlayback = state.value.currentPlayback
                if (currentPlayback != null) {
                    Timber.d("Changing subtitle track to %s", index)
                    saveTrackSelection(index, MediaStreamType.SUBTITLE)
                    _state.update {
                        it.copy(
                            currentPlayback = it.currentPlayback?.copy(subtitleIndex = index),
                        )
                    }

                    // Synthesised-menu mode: the menu entries were built from the player's own
                    // detected text tracks (server PlaybackInfo had no usable subtitle streams).
                    // Select the embedded track directly by ordinal instead of mapping through a
                    // (non-existent / stale) server stream index.
                    if (state.value.currentMediaInfo.synthesisedSubtitles) {
                        val newTracks =
                            withContext(WholphinDispatchers.Main) {
                                val textGroups =
                                    player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
                                val builder =
                                    player.trackSelectionParameters
                                        .buildUpon()
                                        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                                val group = textGroups.getOrNull(index)
                                if (index >= 0 && group != null) {
                                    builder
                                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                        .addOverride(TrackSelectionOverride(group.mediaTrackGroup, 0))
                                } else {
                                    builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                }
                                player.trackSelectionParameters = builder.build()
                                player.currentTracks
                            }
                        val supported = checkForSupport(newTracks)
                        _state.update {
                            it.copy(currentPlayback = it.currentPlayback?.copy(tracks = supported))
                        }
                        return@launchIO
                    }

                    // Resolve ONLY_FORCED to actual track index for playback
                    val resolvedIndex =
                        streamChoiceService.resolveSubtitleIndex(
                            source = currentPlayback.mediaSourceInfo,
                            audioStreamIndex = currentPlayback.audioIndex,
                            item = currentItem.item.data,
                            subtitleIndex = index,
                            prefs = preferences,
                        )

                    changeStreams(
                        item = currentItem.item,
                        sourceId = currentPlayback.mediaSourceInfo.id,
                        audioIndex = currentPlayback.audioIndex,
                        subtitleIndex = resolvedIndex,
                        positionMs = onMain { player.currentPosition },
                        enableDirectPlay = true,
                    )
                } else {
                    Timber.w("Trying to change subtitle, but currentPlayback is null")
                }
            }

        fun changeMaxBitrate(newMaxBitrate: Long) {
            viewModelScope.launchIO {
                val currentPlayback = state.value.currentPlayback
                if (currentPlayback != null) {
                    Timber.d("Changing bitrate to %s", newMaxBitrate)
                    changeStreams(
                        item = currentItem.item,
                        sourceId = currentPlayback.mediaSourceInfo.id,
                        audioIndex = currentPlayback.audioIndex,
                        subtitleIndex = currentPlayback.subtitleIndex,
                        positionMs = onMain { player.currentPosition },
                        enableDirectPlay = true,
                        maxBitrate = newMaxBitrate,
                    )
                } else {
                    Timber.w("Trying to change bitrate, but currentPlayback is null")
                }
            }
        }

        internal suspend fun saveTrackSelection(
            trackIndex: Int,
            type: MediaStreamType,
        ) {
            val itemPlayback =
                itemPlaybackRepository.saveTrackSelection(
                    item = currentItem.item,
                    itemPlayback = state.value.currentItemPlayback,
                    trackIndex = trackIndex,
                    type = type,
                )
            _state.update {
                it.copy(
                    currentItemPlayback = itemPlayback,
                )
            }
        }

        private suspend fun prefetchTrickplay(
            duration: Duration,
            trickplayInfo: TrickplayInfo,
            mediaSourceId: UUID?,
        ) {
            val tilesPerImage = trickplayInfo.tileWidth * trickplayInfo.tileHeight
            val totalCount =
                (duration.inWholeMilliseconds / trickplayInfo.interval).toInt() / tilesPerImage + 1
            (0..<totalCount).forEach {
                val url = getTrickplayUrl(it, trickplayInfo, mediaSourceId)
                context.imageLoader.enqueue(
                    ImageRequest
                        .Builder(context)
                        .data(url)
                        .size(Size.ORIGINAL)
                        .build(),
                )
            }
        }

        fun getTrickplayUrl(
            index: Int,
            trickPlayInfo: TrickplayInfo? = state.value.currentMediaInfo.trickPlayInfo,
            mediaSourceId: UUID? =
                state.value.currentPlayback
                    ?.mediaSourceInfo
                    ?.id
                    ?.toUUIDOrNull(),
        ): String? =
            trickPlayInfo?.let {
                val itemId = currentItem.id
                return api.trickplayApi.getTrickplayTileImageUrl(
                    itemId,
                    trickPlayInfo.width,
                    index,
                    mediaSourceId,
                )
            }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                Timber.v("Playback state is STATE_ENDED")
                offlineDownload?.let { download ->
                    // Finished a download: watched, regardless of the exact duration the player reports.
                    runCatching { queueOfflinePlaystate(download, player.duration, player.duration, forcePlayed = true, why = "ended") }
                }
                if (playlistJob?.isActive == true) {
                    // A play()/advance is mid-flight: this ENDED belongs to the item we
                    // are leaving, and state.nextItem() already points one episode too
                    // far. Acting on it double-advances the playlist.
                    Timber.i("Ignoring STATE_ENDED: playlist item change in flight")
                    return
                }
                viewModelScope.launchDefault {
                    when (val nextItem = state.value.nextItem()) {
                        is PlaylistItem.Intro -> {
                            Timber.v("Next item is intro, so playing immediately")
                            playNextUp()
                        }

                        is PlaylistItem.Media -> {
                            val prefs = preferences.appPreferences.playbackPreferences
                            when {
                                currentItem is PlaylistItem.Intro -> {
                                    Timber.v("Current item is intro, so playing next up immediately")
                                    playNextUp()
                                }

                                prefs.showNextUpWhen == ShowNextUpWhen.NEXT_UP_NEVER && !prefs.autoPlayNext -> {
                                    Timber.v("Never show or auto play next up, returning")
                                    navigationManager.goBack()
                                }

                                prefs.showNextUpWhen != ShowNextUpWhen.NEXT_UP_NEVER -> {
                                    Timber.v("Setting next up to ${nextItem.id}")
                                    _state.update { it.copy(nextUp = nextItem.item) }
                                }

                                else -> {
                                    controllerViewState.showControls()
                                }
                            }
                        }

                        null -> {
                            Timber.v("No next up")
                            navigationManager.goBack()
                        }
                    }
                }
            }
        }

        // Variables for tracking segment state
        @VisibleForTesting
        internal var segmentJob: Job? = null
        private val autoSkippedSegments = mutableSetOf<UUID>()
        private val outroShownSegments = mutableSetOf<UUID>()

        /**
         * Cancels listening for segments and clears current segment state
         */
        private fun resetSegmentState() {
            segmentJob?.cancel()
            positionWatchJob?.cancel()
            autoSkippedSegments.clear()
            outroShownSegments.clear()
            _state.update { it.copy(currentSegment = null) }
        }

        /**
         * This sets up a coroutine to periodically check whether the current playback progress is within a media segment (intro, outro, etc)
         */
        private fun listenForSegments(itemId: UUID, resolverPath: String? = null) {
            segmentJob?.cancel()
            segmentJob =
                viewModelScope.launchIO {
                    val prefs = preferences.appPreferences.playbackPreferences
                    // Debrid .strm has no Jellyfin media segments — source intro/credits from jf-resolve
                    // (chromaprint). Falls back to Jellyfin segments for local content.
                    val segmentItems: List<MediaSegmentDto> =
                        fetchJfResolveSegments(resolverPath, itemId) ?: run {
                            val segments by api.mediaSegmentsApi.getItemSegments(itemId)
                            segments.items
                        }
                    if (segmentItems.isNotEmpty()) {
                        while (isActive) {
                            delay(500L)
                            // Don't evaluate segments until the player is actually playing — otherwise a
                            // Skip button shows over the loading page (position 0 sits inside the intro).
                            if (onMain { player.playbackState } != Player.STATE_READY) {
                                if (state.value.currentSegment != null) {
                                    _state.update { it.copy(currentSegment = null) }
                                }
                                continue
                            }
                            val currentTicks =
                                onMain { player.currentPosition.milliseconds.inWholeTicks }
                            val currentSegment =
                                segmentItems
                                    .firstOrNull {
                                        it.type != MediaSegmentType.UNKNOWN && currentTicks >= it.startTicks && currentTicks < it.endTicks
                                    }
                            if (currentSegment != null &&
                                currentSegment.itemId == this@PlaybackViewModel.itemId
                            ) {
                                if (currentSegment.id !=
                                    state.value.currentSegment
                                        ?.segment
                                        ?.id
                                ) {
                                    Timber.d(
                                        "Found media segment for %s: %s, %s",
                                        currentSegment.itemId,
                                        currentSegment.id,
                                        currentSegment.type,
                                    )
                                }
                                val state = state.value

                                if (currentSegment.type == MediaSegmentType.OUTRO &&
                                    prefs.showNextUpWhen == ShowNextUpWhen.DURING_CREDITS &&
                                    state.hasNext &&
                                    outroShownSegments.add(currentSegment.id)
                                ) {
                                    val nextItem = state.nextItem()
                                    if (nextItem is PlaylistItem.Media) {
                                        Timber.v("Setting next up during outro to ${nextItem?.id}")
                                        _state.update { it.copy(nextUp = nextItem.item) }
                                    }
                                } else {
                                    val behavior =
                                        when (currentSegment.type) {
                                            MediaSegmentType.COMMERCIAL -> prefs.skipCommercials
                                            MediaSegmentType.PREVIEW -> prefs.skipPreviews
                                            MediaSegmentType.RECAP -> prefs.skipRecaps
                                            MediaSegmentType.OUTRO -> prefs.skipOutros
                                            MediaSegmentType.INTRO -> prefs.skipIntros
                                            MediaSegmentType.UNKNOWN -> SkipSegmentBehavior.IGNORE
                                        }
                                    withContext(WholphinDispatchers.Main) {
                                        val newSegment =
                                            when (behavior) {
                                                SkipSegmentBehavior.AUTO_SKIP -> {
                                                    if (autoSkippedSegments.add(currentSegment.id)) {
                                                        onMain { player.seekTo(currentSegment.endTicks.ticks.inWholeMilliseconds + 1) }
                                                        scheduleAudioResync()
                                                    }
                                                    MediaSegmentState(currentSegment, true)
                                                }

                                                SkipSegmentBehavior.ASK_TO_SKIP -> {
                                                    MediaSegmentState(
                                                        currentSegment,
                                                        autoSkippedSegments.contains(currentSegment.id),
                                                    )
                                                }

                                                else -> {
                                                    null
                                                }
                                            }
                                        _state.update { it.copy(currentSegment = newSegment) }
                                    }
                                }
                            } else if (currentSegment == null) {
                                _state.update { it.copy(currentSegment = null) }
                            }
                        }
                    }
                }
        }

        fun updateSegment(
            segmentId: UUID?,
            dismissed: Boolean,
        ) {
            viewModelScope.launchDefault {
                val segment = state.value.currentSegment?.segment
                if (segment != null && segment.id == segmentId) {
                    autoSkippedSegments.add(segment.id)
                    if (dismissed) {
                        _state.update { it.copy(currentSegment = it.currentSegment?.copy(interacted = true)) }
                    } else {
                        _state.update { it.copy(currentSegment = null) }
                        onMain { player.seekTo(segment.endTicks.ticks.inWholeMilliseconds + 1) }
                        scheduleAudioResync()
                    }
                }
            }
        }

        private var audioResyncJob: Job? = null

        /**
         * Some debrid streams lose A/V sync on the FIRST seek after playback starts (e.g. an intro
         * auto-skip). A second seek re-flushes the audio pipeline and restores sync — which is why a
         * manual seek "fixes" it. Do that automatically: shortly after a skip, nudge-seek back a hair
         * (imperceptible) to force the resync.
         */
        private fun scheduleAudioResync() {
            audioResyncJob?.cancel()
            audioResyncJob =
                viewModelScope.launchDefault {
                    delay(700)
                    onMain {
                        val pos = player.currentPosition
                        if (pos > 400) {
                            player.seekTo(pos - 300)
                        }
                    }
                }
        }

        private fun listenForTranscodeReason(): Job =
            viewModelScope.launchIO {
                state.map { it.currentPlayback }.collectLatest {
                    if (it != null && it.playMethod == PlayMethod.TRANSCODE && it.transcodeInfo == null) {
                        try {
                            var transcodeInfo = it.transcodeInfo
                            while (isActive && transcodeInfo == null) {
                                delay(2.seconds)
                                transcodeInfo =
                                    api.sessionApi
                                        .getSessions(deviceId = deviceInfo.id)
                                        .content
                                        .firstOrNull()
                                        ?.transcodingInfo
                                if (transcodeInfo == null) delay(3.seconds)
                            }
                            Timber.v("transcodeInfo=$transcodeInfo")
                            updateCurrentPlayback { current ->
                                current?.copy(transcodeInfo = transcodeInfo)
                            }
                        } catch (ex: Exception) {
                            if (ex !is CancellationException) {
                                Timber.w(ex, "Exception trying to get session info")
                                updateCurrentPlayback { current ->
                                    current?.copy(transcodeInfo = null)
                                }
                            }
                        }
                    }
                }
            }

        private var lastInteractionDate: Date = Date()

        /**
         * Tracks interactions with the UI for passout protection
         */
        fun reportInteraction() {
//            Timber.v("reportInteraction")
            lastInteractionDate = Date()
        }

        fun shouldAutoPlayNextUp(): Boolean =
            preferences.appPreferences.playbackPreferences.let {
                it.autoPlayNext &&
                    if (it.passOutProtectionMs > 0) {
                        (Date().time - lastInteractionDate.time) < it.passOutProtectionMs
                    } else {
                        true
                    }
            }

        fun playNextUp() {
            viewModelScope.launchDefault {
                playlistMutex.withLock {
                    val state = state.value
                    if (state.hasNext) {
                        cancelUpNextEpisode()
                        val nextIndex = state.playlistIndex + 1
                        val item = state.playlist.items[nextIndex]
                        _state.update { it.copy(playlistIndex = nextIndex) }
                        playlistJob?.cancel()
                        playlistJob =
                            viewModelScope.launchDefault {
                                val played = play(item, 0)
                                if (!played) {
                                    playNextUp()
                                }
                            }
                    } else {
                        Timber.w("Attempting to play next, but there are no more items")
                        return@launchDefault
                    }
                }
            }
        }

        fun playPrevious() {
            viewModelScope.launchDefault {
                playlistMutex.withLock {
                    val state = state.value
                    if (state.hasPrevious) {
                        cancelUpNextEpisode()
                        val previousIndex = state.playlistIndex - 1
                        val item = state.playlist.items[previousIndex]
                        _state.update { it.copy(playlistIndex = previousIndex) }
                        playlistJob?.cancel()
                        playlistJob =
                            viewModelScope.launchDefault {
                                val played = play(item, 0)
                                if (!played) {
                                    playPrevious()
                                }
                            }
                    } else {
                        Timber.w("Attempting to play previous, but there is none")
                        return@launchDefault
                    }
                }
            }
        }

        suspend fun cancelUpNextEpisode() {
            _state.update { it.copy(nextUp = null) }
        }

        fun playItemInPlaylist(item: BaseItem) {
            viewModelScope.launchDefault {
                playlistMutex.withLock {
                    val state = state.value
                    val index = state.playlist.items.indexOfFirst { it.id == item.id }
                    if (index in state.playlist.items.indices) {
                        val toPlay = state.playlist.items[index]
                        _state.update { it.copy(playlistIndex = index) }
                        playlistJob?.cancel()
                        playlistJob =
                            viewModelScope.launchDefault {
                                val played = play(toPlay, 0)
                                if (!played) {
                                    playNextUp()
                                }
                            }
                    } else {
                        Timber.w("Item not found in playlist %s", item.id)
                        return@launchDefault
                    }
                }
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            // Fallback subtitle menu: some remote .strm sources return a PlaybackInfo
            // media source with an empty stream list, so getSubtitleStreams() yields an
            // empty menu even though the player has demuxed the embedded subtitle tracks.
            // When the server gave us no subtitle streams, synthesise menu entries from
            // the player's own detected text tracks so they become selectable.
            // Trust the player's demuxed text tracks whenever the built subtitle menu is
            // empty — this covers both a truly empty server stream list AND the case where
            // Jellyfin re-probes the .strm mid-play and repopulates mediaStreams (so a
            // serverHasSubs check flips true) while the menu we actually built stayed empty.
            // The debrid direct-play path feeds ExoPlayer the resolved URL, so the engine —
            // exactly like Just Player did — is the real source of the embedded subs.
            val textGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
            if (textGroups.isNotEmpty() &&
                state.value.currentMediaInfo.subtitleStreams.isEmpty()
            ) {
                val synth =
                    textGroups.mapIndexed { i, g ->
                        val f = g.getTrackFormat(0)
                        val langName =
                            f.language
                                ?.let {
                                    runCatching { java.util.Locale(it).displayLanguage }
                                        .getOrNull()
                                        ?.takeIf { n -> n.isNotBlank() } ?: it
                                } ?: "Track ${i + 1}"
                        val title = f.label?.let { "$langName ($it)" } ?: langName
                        SimpleMediaStream(index = i, streamTitle = f.label, displayTitle = title)
                    }
                _state.update {
                    it.copy(
                        currentMediaInfo =
                            it.currentMediaInfo.copy(
                                subtitleStreams = synth,
                                synthesisedSubtitles = true,
                            ),
                    )
                }
                android.util.Log.i("WholphinSUB", "synthesised ${synth.size} subtitle menu entries from player text tracks")

                // The normal server-side subtitle selection couldn't run (source had no streams),
                // so nothing got enabled. When the user's mode is ALWAYS, auto-enable the preferred
                // (English) synthesised track — otherwise the menu is populated but subs stay OFF on
                // first play of an unprobed .strm. One-shot: guarded by subtitleStreams being empty
                // above, which stops being true the moment we synthesise the menu below.
                val trackLangs = textGroups.map { it.getTrackFormat(0).language }
                val autoOrdinal =
                    streamChoiceService.chooseSynthSubtitleOrdinal(
                        trackLanguages = trackLangs,
                        itemPlayback = state.value.currentItemPlayback,
                        stc = emptyList(),
                        prefs = preferences,
                    )
                // Keep logging the inputs: this is how the dead guard below was found (the
                // ordinal was always right, the guard always false), and it is the only
                // confirmation available that the auto-enable actually fired on a real play.
                android.util.Log.i(
                    "WholphinSUB",
                    "synth auto-enable check: ordinal=" + autoOrdinal +
                        " langs=" + trackLangs +
                        " currentPlaybackSubIndex=" + state.value.currentPlayback?.subtitleIndex +
                        " itemPlaybackSubIndex=" + state.value.currentItemPlayback?.subtitleIndex +
                        " appSubtitleMode=" + preferences.userPreferences?.subtitleMode +
                        " textGroups=" + textGroups.size,
                )
                // NOT `== null`: changeStreams() stores `subtitleIndex ?: TrackIndex.DISABLED`, so a
                // source with no subtitle streams to choose from — exactly the case that got us
                // here — lands on DISABLED (-2) and the old null check could never pass. A
                // *deliberate* user "subtitles off" is carried on itemPlayback and is honoured
                // inside chooseSynthSubtitleOrdinal(), so anything below 0 means "server picked
                // nothing", not "the user said no".
                val currentSubIndex = state.value.currentPlayback?.subtitleIndex
                if (autoOrdinal != null && (currentSubIndex == null || currentSubIndex < 0)) {
                    if (textGroups.getOrNull(autoOrdinal) == null) {
                        android.util.Log.i(
                            "WholphinSUB",
                            "synth auto-enable ABORTED: no text group at ordinal " + autoOrdinal,
                        )
                    }
                    textGroups.getOrNull(autoOrdinal)?.let { group ->
                        val builder =
                            player.trackSelectionParameters
                                .buildUpon()
                                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .addOverride(TrackSelectionOverride(group.mediaTrackGroup, 0))
                        player.trackSelectionParameters = builder.build()
                        _state.update {
                            it.copy(currentPlayback = it.currentPlayback?.copy(subtitleIndex = autoOrdinal))
                        }
                        android.util.Log.i(
                            "WholphinSUB",
                            "auto-enabled synth subtitle ordinal=$autoOrdinal lang=${trackLangs.getOrNull(autoOrdinal)}",
                        )
                    }
                }
            }
            if (textGroups.isNotEmpty()) {
                // Embedded text tracks exist, so the synthesised menu owns subtitles from here on.
                pendingProbeSubtitleStreams = null
            } else if (tracks.groups.isNotEmpty()) {
                // The player has reported its tracks and has no text tracks at all, so the
                // embedded-subs path cannot serve this file. Now — and only now — use the
                // subtitle list the background probe parked for us (external delivery).
                pendingProbeSubtitleStreams?.let { parked ->
                    pendingProbeSubtitleStreams = null
                    if (state.value.currentMediaInfo.subtitleStreams.isEmpty()) {
                        android.util.Log.i(
                            "WholphinSUB",
                            "no player text tracks: using ${parked.size} probed server subtitle stream(s)",
                        )
                        _state.update {
                            it.copy(
                                currentMediaInfo = it.currentMediaInfo.copy(subtitleStreams = parked),
                            )
                        }
                    }
                }
            }
            updateCurrentPlayback {
                it?.copy(
                    tracks = checkForSupport(tracks),
                )
            }
        }

        override fun onCues(cueGroup: CueGroup) {
            _state.update { it.copy(subtitleCues = cueGroup.cues) }
        }

        override fun onPlayerError(error: PlaybackException) {
            Timber.e(error, "Playback error")
            viewModelScope.launch(WholphinDispatchers.Main + ExceptionHandler()) {
                state.value.currentPlayback?.let {
                    when (it.playMethod) {
                        PlayMethod.TRANSCODE -> {
                            _state.update {
                                it.copy(
                                    loading =
                                        LoadingState.Error(
                                            "Error during playback",
                                            error,
                                        ),
                                )
                            }
                        }

                        PlayMethod.DIRECT_STREAM, PlayMethod.DIRECT_PLAY -> {
                            Timber.w("Playback error during ${it.playMethod}, falling back to transcoding")
                            val currentPlayback = state.value.currentPlayback
                            if (currentPlayback == null) {
                                Timber.w("Playback error, currentPlayback is null")
                            }
                            changeStreams(
                                item = currentItem.item,
                                sourceId = currentPlayback?.mediaSourceInfo?.id,
                                audioIndex = currentPlayback?.audioIndex,
                                subtitleIndex = currentPlayback?.subtitleIndex,
                                positionMs = player.currentPosition,
                                enableDirectPlay = false,
                                enableDirectStream = false,
                            )
                            withContext(WholphinDispatchers.Main) {
                                player.prepare()
                                player.play()
                            }
                        }
                    }
                }
            }
        }

        fun release() {
            Timber.v("release")
            disconnectPlayer()
            activityListener = null
        }

        fun subscribeToWebSocket() {
            subscribeJob?.cancel()
            try {
                subscribeJob =
                    viewModelScope.launch {
                        coroutineScope {
                            api.webSocket
                                .subscribe<PlaystateMessage>()
                                .onEach { message ->
                                    message.data?.let { request ->
                                        Timber.v("Received playstate request: %s", request)
                                        withContext(WholphinDispatchers.Main) {
                                            handlePlaystateRequest(request)
                                        }
                                    }
                                }.catch { ex ->
                                    Timber.e(ex, "Error in websocket subscription")
                                }.launchIn(this)
                        }
                    }
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                Timber.e(ex, "Error in playback websocket subscription")
                if (viewModelScope.isActive) {
                    subscribeToWebSocket()
                }
            }
        }

        private suspend fun handlePlaystateRequest(request: PlaystateRequest) =
            withContext(WholphinDispatchers.Main) {
                when (request.command) {
                    PlaystateCommand.STOP -> {
                        release()
                        navigationManager.goBack()
                    }

                    PlaystateCommand.PAUSE -> {
                        player.pause()
                    }

                    PlaystateCommand.UNPAUSE -> {
                        player.play()
                    }

                    PlaystateCommand.NEXT_TRACK -> {
                        playNextUp()
                    }

                    PlaystateCommand.PREVIOUS_TRACK -> {
                        playPrevious()
                    }

                    PlaystateCommand.SEEK -> {
                        request.seekPositionTicks?.ticks?.let {
                            player.seekTo(it.inWholeMilliseconds)
                        }
                    }

                    PlaystateCommand.REWIND -> {
                        player.seekBack(
                            preferences.appPreferences.playbackPreferences.skipBackMs.milliseconds,
                        )
                    }

                    PlaystateCommand.FAST_FORWARD -> {
                        player.seekForward(
                            preferences.appPreferences.playbackPreferences.skipForwardMs.milliseconds,
                        )
                    }

                    PlaystateCommand.PLAY_PAUSE -> {
                        Util.handlePlayPauseButtonAction(player)
                    }
                }
            }

        /**
         * Atomically update [currentMediaInfo]
         */
        /**
         * After a pre-warm bypass the menus may have been built from a never-probed item
         * (empty stream lists). Backfill them from the background probe result; playback
         * itself is untouched.
         */
        private suspend fun hydrateStreamsFromBackgroundProbe(
            itemId: UUID,
            sourceId: String?,
            response: PlaybackInfoResponse,
        ) {
            val source =
                response.mediaSources.firstOrNull { sourceId == null || it.id == sourceId }
                    ?: return
            // Cache before the current-item check: this is the only copy of a source carrying
            // real stream indexes for a .strm the bypass had to start from an empty one, and a
            // pre-warmed probe can land after the user has already moved on.
            source.id?.let { id ->
                // Bounded: one entry per episode played in this session is plenty.
                if (probedSources.size > PROBE_CACHE_LIMIT) probedSources.clear()
                probedSources[probeKey(itemId, id)] = source
            }
            if (this.itemId != itemId) return
            val audioStreams = getAudioStreams(source)
            val subtitleStreams = getSubtitleStreams(source)
            if (audioStreams.isEmpty() && subtitleStreams.isEmpty()) return

            // Subtitles are NOT ours to fill in here by default. On this path ExoPlayer demuxes
            // the embedded text tracks itself, and the menu synthesised from those tracks is the
            // only one that both auto-enables and switches track in place. Overwriting it with
            // the server's list closed the auto-enable gate (subtitleStreams stopped being
            // empty) AND sent a manual pick down the server-index route: full restart ->
            // index NOT_FOUND on the empty static source -> transcode fallback -> nothing plays.
            // null = the player has not reported any tracks yet.
            val playerHasTextTracks: Boolean? =
                onMain {
                    val groups = player.currentTracks.groups
                    if (groups.isEmpty()) null else groups.any { it.type == C.TRACK_TYPE_TEXT }
                }
            val menu = state.value.currentMediaInfo
            val takeSubtitles =
                when {
                    // The synthesised menu owns subtitles; leave it alone.
                    menu.synthesisedSubtitles -> false
                    // A real server-built menu is already up: a fresher list is an improvement.
                    menu.subtitleStreams.isNotEmpty() -> true
                    // Player has tracks but no text ones, so subtitles must come from the server.
                    playerHasTextTracks == false -> true
                    else -> false
                }
            pendingProbeSubtitleStreams =
                if (!takeSubtitles && playerHasTextTracks == null && subtitleStreams.isNotEmpty()) {
                    subtitleStreams
                } else {
                    null
                }
            Timber.i(
                "probe bypass: hydrated %d audio / %d subtitle stream(s) for %s (subsTaken=%b playerText=%s)",
                audioStreams.size,
                subtitleStreams.size,
                itemId,
                takeSubtitles,
                playerHasTextTracks,
            )
            updateCurrentMedia {
                var updated = it
                if (audioStreams.isNotEmpty()) updated = updated.copy(audioStreams = audioStreams)
                if (takeSubtitles) updated = updated.copy(subtitleStreams = subtitleStreams)
                updated
            }
        }

        private fun probeKey(
            itemId: UUID,
            sourceId: String,
        ) = "$itemId|$sourceId"

        private fun MediaSourceInfo.isDebridDirectPlay(): Boolean =
            protocol == MediaProtocol.HTTP &&
                isRemote &&
                supportsDirectPlay &&
                path.isJfResolvePath()

        internal suspend fun updateCurrentMedia(block: (CurrentMediaInfo) -> CurrentMediaInfo) =
            withContext(WholphinDispatchers.Default) {
                _state.update {
                    it.copy(currentMediaInfo = block.invoke(it.currentMediaInfo))
                }
            }

        private fun updateDecoder(
            decoderName: String,
            type: MediaType,
        ) {
            viewModelScope.launchDefault {
                val codecInfo =
                    MediaCodecList(MediaCodecList.ALL_CODECS)
                        .codecInfos
                        .firstOrNull { !it.isEncoder && it.name == decoderName }
                val decoderString =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        if (codecInfo?.isHardwareAccelerated == true) {
                            "$decoderName (HW)"
                        } else {
                            decoderName
                        }
                    } else {
                        decoderName
                    }
                updateCurrentPlayback {
                    when (type) {
                        MediaType.VIDEO -> it?.copy(videoDecoder = decoderString)
                        MediaType.AUDIO -> it?.copy(audioDecoder = decoderString)
                        else -> throw IllegalArgumentException("Unsupported type: $type")
                    }
                }
            }
        }

        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            Timber.v("onVideoDecoderInitialized: decoder=$decoderName")
            updateDecoder(decoderName, MediaType.VIDEO)
        }

        override fun onVideoDisabled(
            eventTime: AnalyticsListener.EventTime,
            decoderCounters: DecoderCounters,
        ) {
            Timber.d("onVideoDisabled")
            updateCurrentPlayback { it?.copy(videoDecoder = null) }
        }

        override fun onVideoInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            decoderReuseEvaluation?.let { decoder ->
                if (decoder.result != DecoderReuseEvaluation.REUSE_RESULT_NO) {
                    Timber.d("onVideoInputFormatChanged: decoder=${decoder.decoderName}")
                    updateDecoder(decoder.decoderName, MediaType.VIDEO)
                }
            }
        }

        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            Timber.d("decoder: onAudioDecoderInitialized: decoder=$decoderName")
            updateDecoder(decoderName, MediaType.AUDIO)
        }

        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            decoderReuseEvaluation?.let { decoder ->
                if (decoder.result != DecoderReuseEvaluation.REUSE_RESULT_NO) {
                    Timber.d("decoder: onAudioInputFormatChanged: decoder=${decoder.decoderName}")
                    updateDecoder(decoder.decoderName, MediaType.AUDIO)
                }
            }
        }

        override fun onAudioDisabled(
            eventTime: AnalyticsListener.EventTime,
            decoderCounters: DecoderCounters,
        ) {
            Timber.d("decoder: onAudioDisabled")
            updateCurrentPlayback { it?.copy(audioDecoder = null) }
        }

        private var subtitleDelaySaveJob: Job? = null

        fun updateSubtitleDelay(delta: Duration) {
            subtitleDelaySaveJob?.cancel()
            updateCurrentPlayback {
                it?.let {
                    val newDelay = it.subtitleDelay + delta
                    val result = it.copy(subtitleDelay = it.subtitleDelay + delta)
                    subtitleDelaySaveJob =
                        viewModelScope.launchIO {
                            // Debounce & save
                            state.value.currentItemPlayback?.let { item ->
                                delay(1500)
                                itemPlaybackRepository.saveTrackModifications(
                                    item.itemId,
                                    item.subtitleIndex,
                                    newDelay,
                                )
                            }
                        }
                    result
                }
            }
        }

        suspend fun loadSubtitleDelay() {
            state.value.currentPlayback?.let {
                if (it.subtitleIndexEnabled) {
                    val result =
                        itemPlaybackRepository.getTrackModifications(it.item.id, it.subtitleIndex)
                    if (result != null) {
                        Timber.v(
                            "Loading subtitle delay %s for track=%s, itemId=%s",
                            result.delayMs,
                            it.subtitleIndex,
                            it.item.id,
                        )
                        updateCurrentPlayback { it?.copy(subtitleDelay = result.delayMs.milliseconds) }
                    }
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            screensaverService.keepScreenOn(isPlaying)
            if (!isPlaying) {
                // Paused (or buffering/ended) while playing a download: remember where we are now so a
                // reconnect pushes the real position even if the app is killed before stop.
                offlineDownload?.let { download ->
                    runCatching { queueOfflinePlaystate(download, player.currentPosition, player.duration, why = "pause") }
                }
            }
        }

        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
            val player = this@PlaybackViewModel.player
            if (availableCommands.contains(Player.COMMAND_PREPARE) && player is MpvPlayer) {
                // MpvPlayer is initialized, so configure subtitles
                Timber.i("Applying subtitle config to MPV")
                viewModelScope.launchDefault {
                    val configuration = context.resources.configuration
                    val density = Density(context.resources.displayMetrics.density)
                    preferences.appPreferences.interfacePreferences.subtitlesPreferences.applyToMpv(
                        configuration,
                        density,
                    )
                }
            }
        }

        fun updateDensity(density: Density) {
            Timber.d("Density changed")
            viewModelScope.launchDefault {
                val availableCommands = onMain { player.availableCommands }
                if (availableCommands.contains(Player.COMMAND_PREPARE) && player is MpvPlayer) {
                    Timber.i("Applying density change for subtitle config to MPV")
                    val configuration = context.resources.configuration
                    preferences.appPreferences.interfacePreferences.subtitlesPreferences.applyToMpv(
                        configuration,
                        density,
                    )
                }
            }
        }

        override fun onBandwidthEstimate(
            eventTime: AnalyticsListener.EventTime,
            totalLoadTimeMs: Int,
            totalBytesLoaded: Long,
            bitrateEstimate: Long,
        ) {
            Timber.v(
                "onBandwidthEstimate: totalLoadTimeMs=%s, totalBytesLoaded=%s, bitrateEstimate=%s",
                totalLoadTimeMs,
                totalBytesLoaded,
                bitrateEstimate,
            )
            if (totalLoadTimeMs > 0 && totalBytesLoaded > 0) {
                _state.update {
                    it.copy(
                        analyticsState =
                            it.analyticsState.copy(
                                bitrate = formatBitrate((totalBytesLoaded.toDouble() / (totalLoadTimeMs / 1000.0) * 8).roundToInt()),
                                bitrateEstimate = formatBitrate(bitrateEstimate.toInt()),
                            ),
                    )
                }
            }
        }

        override fun onDroppedVideoFrames(
            eventTime: AnalyticsListener.EventTime,
            droppedFrames: Int,
            elapsedMs: Long,
        ) {
            _state.update {
                it.copy(
                    analyticsState =
                        it.analyticsState.copy(
                            droppedFrames = it.analyticsState.droppedFrames + droppedFrames,
                        ),
                )
            }
        }
    }

private const val PRELOAD_LEAD_MS = 5 * 60 * 1000L // pre-warm the next episode 5 min before the end
private const val PROBE_CACHE_LIMIT = 16 // background-probe sources kept per playback session
private const val NEXTUP_TAIL_MS = 60 * 1000L // show Next Up card in the last 60s (credits) for debrid
private const val PREWARM_TTL_MS = 45 * 60 * 1000L // debrid links live ~60 min; keep the stash under that

// Live resolve-status polling (see ResolveProgressClient).
private const val PROGRESS_POLL_INTERVAL_MS = 700L
private const val PROGRESS_PATH_LOOKUP_TIMEOUT_MS = 6_000L
private const val OFFLINE_WATCHED_FRACTION = 0.9 // matches WATCHED_PERCENT = 90 used elsewhere
private const val PROGRESS_STALE_PHASE_MS = 6_000L // a phase this old gets a running count appended
private const val PROGRESS_UNSUPPORTED_STRIKES = 4 // consecutive dead polls before giving up on live status

// A cold debrid playback-info call waits on Jellyfin's ffprobe, which waits on jf-resolve's
// candidate walk. Worst case measured: 53s. The SDK default of 30s cut it short and hung the
// loading page, so this one call gets a much larger budget.
private val PLAYBACK_INFO_TIMEOUT = 120.seconds
private const val PLAYBACK_INFO_ATTEMPTS = 2

private data class PrewarmedUrl(
    val itemId: UUID,
    val url: String,
    val atMs: Long,
)

