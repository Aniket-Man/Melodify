package com.aniket.melodify.app.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.aniket.melodify.app.R
import com.aniket.melodify.app.playback.MusicPlayerState
import com.aniket.melodify.app.playback.PlaybackAudioEvidence
import com.aniket.melodify.app.playback.mediaIdKey
import java.text.NumberFormat

internal fun MusicPlayerState.currentPlaybackAudio(): PlaybackAudioEvidence? =
    if (isCasting || error != null) null else playbackAudioEvidence?.takeIf { it.recordingKey == current?.mediaIdKey() }

@Composable
internal fun playbackAudioLabel(state: MusicPlayerState): String? {
    val proof = state.currentPlaybackAudio() ?: return null
    val codec = proof.codec ?: return null
    val detail = when {
        proof.losslessFallback -> stringResource(R.string.melodify_audio_lossy_fallback, codec.label)
        codec.lossless -> {
            val rate = proof.sampleRateHz?.let {
                NumberFormat.getNumberInstance().apply { maximumFractionDigits = 3 }.format(it / 1000.0)
            }
            listOfNotNull(
                stringResource(R.string.melodify_audio_lossless_format, codec.label),
                proof.bitDepth?.let { stringResource(R.string.melodify_audio_bit_depth, it) },
                rate?.let { stringResource(R.string.melodify_audio_sample_rate, it) },
            ).joinToString(" · ")
        }
        else -> stringResource(R.string.melodify_audio_lossy_format, codec.label)
    }
    val bitrate = proof.bitrateKbps?.takeUnless { codec.lossless }
        ?.let { stringResource(R.string.melodify_audio_bitrate, it) }
    return listOfNotNull(proof.source?.takeIf { it.isNotBlank() }, detail, bitrate).joinToString(" · ")
}
