package com.github.damontecres.wholphin.test

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import com.github.damontecres.wholphin.ui.playback.TracksChangedListener
import io.mockk.every
import io.mockk.mockk
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The resolver swapped copies: the server's old probe lists one audio track and no subtitles, but
 * the file playing has English text tracks that were already auto-enabled. Setting up the audio
 * must not switch them off (2026-12-22).
 */
class TestKeepPlayerSubtitles {
    private val tracks =
        Tracks(
            listOf("1" to "video/avc", "2" to "audio/mp4a-latm", "3" to "application/x-subrip").map { (id, mime) ->
                Tracks.Group(
                    TrackGroup(Format.Builder().setId(id).setSampleMimeType(mime).build()),
                    false,
                    intArrayOf(C.FORMAT_HANDLED),
                    booleanArrayOf(false),
                )
            },
        )
    private val textGroup = tracks.groups.first { it.type == C.TRACK_TYPE_TEXT }.mediaTrackGroup
    private var params: TrackSelectionParameters =
        TrackSelectionParameters.Builder().addOverride(TrackSelectionOverride(textGroup, 0)).build()
    private var failed = false

    private fun run(
        subtitleIndex: Int?,
        keep: Boolean,
    ) {
        val audio =
            mockk<MediaStream> {
                every { index } returns 1
                every { type } returns MediaStreamType.AUDIO
            }
        val source = mockk<MediaSourceInfo> { every { mediaStreams } returns listOf(audio) }
        val player = mockk<Player>(relaxed = true)
        every { player.currentTracks } returns tracks
        every { player.trackSelectionParameters } answers { params }
        every { player.trackSelectionParameters = any() } answers { params = firstArg() }
        TracksChangedListener(player, 1, subtitleIndex, source, { failed = true }, { keep })
            .onTracksChanged(tracks)
        assertFalse(failed && subtitleIndex == null)
    }

    private fun textOn() =
        C.TRACK_TYPE_TEXT !in params.disabledTrackTypes && params.overrides.containsKey(textGroup)

    @Test
    fun `auto-enabled subtitles survive a server source that lists none`() {
        run(subtitleIndex = null, keep = true)
        assertTrue(textOn())
        assertEquals(1, params.overrides.keys.count { it.type == C.TRACK_TYPE_AUDIO })
    }

    @Test
    fun `subtitles still go off when nothing was auto-enabled`() {
        run(subtitleIndex = null, keep = false)
        assertFalse(textOn())
    }

    @Test
    fun `a deliberate off always wins`() {
        run(subtitleIndex = -2, keep = true)
        assertFalse(textOn())
    }
}
