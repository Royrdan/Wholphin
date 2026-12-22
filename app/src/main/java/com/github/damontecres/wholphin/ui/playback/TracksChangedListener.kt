package com.github.damontecres.wholphin.ui.playback

import androidx.media3.common.Player
import androidx.media3.common.Tracks
import org.jellyfin.sdk.model.api.MediaSourceInfo
import timber.log.Timber

class TracksChangedListener(
    val player: Player,
    val audioIndex: Int?,
    val subtitleIndex: Int?,
    val source: MediaSourceInfo,
    val onFailure: () -> Unit,
    /**
     * True when subtitles were already switched on from the player's own text tracks. [source] can
     * describe a different file than the one playing (the resolver swapped copies and the server
     * still has the old probe), so its "no subtitles" must not switch those off again.
     */
    val keepPlayerSubtitles: () -> Boolean = { false },
) : Player.Listener {
    override fun onTracksChanged(tracks: Tracks) {
        Timber.v("onTracksChanged: $tracks")
        if (tracks.groups.isNotEmpty()) {
            val result =
                TrackSelectionUtils.createTrackSelections(
                    player.trackSelectionParameters,
                    player.currentTracks,
                    audioIndex,
                    subtitleIndex,
                    source,
                    keepTextSelection = subtitleIndex == null && keepPlayerSubtitles(),
                )
            Timber.v("onTracksChanged: %s", result)
            player.removeListener(this)
            if (result.bothSelected) {
                player.trackSelectionParameters =
                    result.trackSelectionParameters
            } else {
                // Fall back to transcoding
                Timber.w(
                    "Failed to select tracks, falling back to transcoding: %s",
                    result,
                )
                onFailure.invoke()
            }
        }
    }
}
