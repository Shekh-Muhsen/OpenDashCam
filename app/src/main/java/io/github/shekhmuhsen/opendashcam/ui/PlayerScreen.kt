package io.github.shekhmuhsen.opendashcam.ui

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.ui.PlayerView
import io.github.shekhmuhsen.opendashcam.core.formatSpeed
import io.github.shekhmuhsen.opendashcam.tr
import java.io.File
import java.text.DateFormat
import java.util.Date

/** Plays the clips of a trip one after another, beginning with the chosen clip. */
@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(model: MainViewModel, row: TripRow, first: Long, back: () -> Unit) {
    val context = LocalContext.current
    val clips = remember { row.clips }
    var current by remember { mutableStateOf(first) }
    var state by remember { mutableIntStateOf(Player.STATE_IDLE) }
    var problem by remember { mutableStateOf(false) }
    val player = remember {
        // Some phones have a hardware decoder that fails on some videos. Another decoder is tried then.
        val broken = mutableSetOf<String>()
        val decoders = MediaCodecSelector { mime, secure, tunneling ->
            val all = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
            all.filter { it.name !in broken }.ifEmpty { all }
        }
        ExoPlayer.Builder(context, DefaultRenderersFactory(context).setMediaCodecSelector(decoders).setEnableDecoderFallback(true)).setAudioAttributes(AudioAttributes.DEFAULT, true).setHandleAudioBecomingNoisy(true).build().apply {
            addListener(object : Player.Listener {
                override fun onMediaItemTransition(item: MediaItem?, reason: Int) { item?.let { current = it.mediaId.toLong() } }
                override fun onPlaybackStateChanged(now: Int) {
                    state = now
                    if (now == Player.STATE_READY) Log.i("OpenDashCam", "Player ready seekable $isCurrentMediaItemSeekable length $duration")
                    if (now == Player.STATE_ENDED) Log.i("OpenDashCam", "Player ended")
                }
                override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) Log.i("OpenDashCam", "Player moved to ${new.positionMs}")
                }
                override fun onPlayerError(error: PlaybackException) {
                    val decoder = (error.cause as? MediaCodecDecoderException)?.codecInfo?.name
                    if (decoder != null && broken.add(decoder)) {
                        Log.w("OpenDashCam", "Trying another decoder than $decoder", error)
                        prepare()
                        return
                    }
                    Log.e("OpenDashCam", "Clip cannot be played", error)
                    if (hasNextMediaItem()) { seekToNextMediaItem(); prepare() } else problem = true
                }
            })
            playWhenReady = true
        }
    }
    BackHandler(onBack = back)
    DisposableEffect(player) { onDispose { player.release() } }
    LifecycleStartEffect(player) { onStopOrDispose { player.pause() } }
    LaunchedEffect(player) {
        // Each clip is made ready while the one before it plays.
        val start = clips.indexOfFirst { it.id == first }.coerceAtLeast(0)
        var before = 0
        for (i in (start until clips.size) + (0 until start)) {
            val clip = clips[i]
            model.exporter.makeSeekable(clip)
            if (!File(clip.path).exists()) continue
            val item = MediaItem.Builder().setUri(model.store.uri(clip)).setMediaId(clip.id.toString()).build()
            val waited = player.playbackState == Player.STATE_ENDED && i > start
            if (i >= start) player.addMediaItem(item) else player.addMediaItem(before++, item)
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            if (waited) player.seekToNextMediaItem()
        }
        if (player.mediaItemCount == 0) problem = true
    }
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        val index = clips.indexOfFirst { it.id == current }
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(back, Modifier.heightIn(min = 48.dp)) { Text("←  " + tr("Back", "ফিরে যান"), color = Color.White) }
            clips.getOrNull(index)?.let { c ->
                Column {
                    Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(c.startedAt)), color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Text(tr("Clip %1\$d of %2\$d", "ক্লিপ %1\$d / %2\$d").format(index + 1, clips.size) + "  •  " + tr("recorded at", "রেকর্ড গতি") + " " + formatSpeed(c.speed),
                        color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            AndroidView({ c ->
                PlayerView(c).also { it.player = player }.apply {
                    keepScreenOn = true
                    setShowSubtitleButton(false)
                    setShowRewindButton(true); setShowFastForwardButton(true)
                }
            }, Modifier.fillMaxSize(), update = { it.useController = !problem }, onRelease = { it.player = null })
            if (problem) Text(tr("This video cannot be played.", "ভিডিওটি চালানো যাচ্ছে না।"), color = Color.White)
            else if (state == Player.STATE_IDLE || state == Player.STATE_BUFFERING) CircularProgressIndicator()
        }
    }
}
