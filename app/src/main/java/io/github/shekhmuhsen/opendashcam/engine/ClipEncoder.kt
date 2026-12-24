package io.github.shekhmuhsen.opendashcam.engine

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.FragmentedMp4Muxer
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import io.github.shekhmuhsen.opendashcam.core.Timing
import kotlin.concurrent.thread

data class VideoSpec(val width: Int, val height: Int, val fps: Int, val bps: Int, val audio: Boolean, val speed: Float, val codec: String)

object Codecs {
    private val mimes = mapOf(
        "AV1" to MediaFormat.MIMETYPE_VIDEO_AV1, "HEVC" to MediaFormat.MIMETYPE_VIDEO_HEVC, "H264" to MediaFormat.MIMETYPE_VIDEO_AVC,
    )

    fun hardware(mime: String) = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .firstOrNull { it.isEncoder && it.isHardwareAccelerated && mime in it.supportedTypes }

    fun available() = mimes.filter { it.key == "H264" || hardware(it.value) != null }.keys.toList()

    /** The chosen codec first, H.264 last because every phone has it. */
    fun order(choice: String) = listOfNotNull(mimes[choice].takeIf { choice in available() }, MediaFormat.MIMETYPE_VIDEO_AVC).distinct()
}

/** Writes one clip as fragmented MP4, so a crash loses at most the last second or two. */
@OptIn(UnstableApi::class)
class ClipEncoder(val file: File, val spec: VideoSpec) {
    private val video: MediaCodec
    private val audio: MediaCodec?
    val surface: Surface
    val gate = io.github.shekhmuhsen.opendashcam.core.FrameGate(spec.fps, spec.speed)
    val createdAt = System.currentTimeMillis()

    /** Set by the engine when the first frame may be drawn. */
    @Volatile var startNanos = 0L
    @Volatile var realNanos = 0L
    @Volatile var lastPtsUs = 0L
    @Volatile var failed = false

    private val output = FileOutputStream(file)
    private val muxer = FragmentedMp4Muxer.Builder(output).setFragmentDurationMs(1_000).build()
    private val lock = Any()
    private val audioLock = Any()
    private var videoTrack = -1
    private var audioTrack = -1
    private var audioPtsUs = -1L
    private var audioEnded = false
    private val waiting = ArrayList<Triple<Boolean, ByteBuffer, BufferInfo>>()
    private val drainer: Thread

    init {
        var codec: MediaCodec? = null
        var error: Exception? = null
        for (mime in Codecs.order(spec.codec)) try {
            codec = openVideo(mime)
            break
        } catch (e: Exception) { error = e }
        video = codec ?: throw IllegalStateException("No video encoder works at ${spec.width}x${spec.height}", error)
        surface = video.createInputSurface()
        video.start()
        audio = if (spec.audio) MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, AudioInput.RATE, 1).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        } else null
        drainer = thread(name = "clip-video") { drainVideo() }
    }

    private fun openVideo(mime: String): MediaCodec {
        val codec = Codecs.hardware(mime)?.let { MediaCodec.createByCodecName(it.name) } ?: MediaCodec.createEncoderByType(mime)
        try {
            val vbr = codec.codecInfo.getCapabilitiesForType(mime).encoderCapabilities!!
                .isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            codec.configure(MediaFormat.createVideoFormat(mime, spec.width, spec.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, spec.bps)
                setInteger(MediaFormat.KEY_FRAME_RATE, spec.fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                setInteger(MediaFormat.KEY_BITRATE_MODE, if (vbr) MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                else MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            return codec
        } catch (e: Exception) { codec.release(); throw e }
    }

    private fun drainVideo() {
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                val i = video.dequeueOutputBuffer(info, 20_000)
                if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) addTrack(true, video.outputFormat)
                if (i < 0) continue
                write(true, video.getOutputBuffer(i)!!, info)
                video.releaseOutputBuffer(i, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            }
        } catch (e: Exception) { failed = true; Log.e("OpenDashCam", "Video encoder failed", e) }
    }

    private fun addTrack(isVideo: Boolean, format: MediaFormat) = synchronized(lock) {
        val id = muxer.addTrack(MediaFormatUtil.createFormatFromMediaFormat(format))
        if (isVideo) videoTrack = id else audioTrack = id
        if (videoTrack >= 0 && (audio == null || audioTrack >= 0)) {
            waiting.forEach { (v, data, info) -> muxer.writeSampleData(if (v) videoTrack else audioTrack, data, info) }
            waiting.clear()
        }
    }

    private var held: Pair<ByteBuffer, BufferInfo>? = null
    private var beforeHeldUs = 0L

    private fun write(isVideo: Boolean, data: ByteBuffer, info: MediaCodec.BufferInfo) = synchronized(lock) {
        if (info.size == 0 || info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return@synchronized
        data.position(info.offset).limit(info.offset + info.size)
        val out = BufferInfo(info.presentationTimeUs, info.size, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
        if (!isVideo) { put(false, data, out); return@synchronized }
        releaseHeld(if (out.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) out.presentationTimeUs else null)
        held = ByteBuffer.allocateDirect(info.size).put(data).apply { flip() } to out
    }

    /**
     * The file stores how long each picture lasts, and the muxer repeats the previous length for the last picture of a
     * fragment. After a stall that would make the video too long. Placing that picture midway makes the sum exact.
     */
    private fun releaseHeld(fragmentEndUs: Long?) {
        val (data, info) = held ?: return
        held = null
        val at = fragmentEndUs?.let { Timing.lastFrameUs(beforeHeldUs, info.presentationTimeUs, it) } ?: info.presentationTimeUs
        put(true, data, BufferInfo(at, info.size, info.flags))
        beforeHeldUs = at
    }

    private fun put(isVideo: Boolean, data: ByteBuffer, out: BufferInfo) {
        if (videoTrack >= 0 && (audio == null || audioTrack >= 0)) {
            muxer.writeSampleData(if (isVideo) videoTrack else audioTrack, data, out)
        } else {
            waiting += Triple(isVideo, ByteBuffer.allocateDirect(out.size).put(data).apply { flip() }, out)
        }
    }

    /** Called on the microphone thread with 16-bit mono sound. */
    fun feedAudio(pcm: ByteArray, size: Int, nowNanos: Long) {
        val codec = audio ?: return
        if (startNanos == 0L) return
        synchronized(audioLock) {
            if (audioEnded) return
            try {
                // The picture has ended, so the sound ends too.
                if (realNanos != 0L && audioPtsUs >= realNanos / 1000) return
                val lengthUs = size / 2 * 1_000_000L / AudioInput.RATE
                val heardAt = maxOf(0, (nowNanos - startNanos) / 1000 - lengthUs)
                // A busy phone can lose sound. Skip the gap so that the rest stays in step with the picture.
                if (audioPtsUs < 0 || heardAt - audioPtsUs > 500_000) audioPtsUs = heardAt
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    codec.getInputBuffer(i)!!.apply { clear(); put(pcm, 0, size) }
                    codec.queueInputBuffer(i, 0, size, audioPtsUs, 0)
                }
                audioPtsUs += lengthUs
                drainAudio(false)
            } catch (e: IllegalStateException) { Log.e("OpenDashCam", "Audio encoder failed", e) }
        }
    }

    private fun drainAudio(toEnd: Boolean) {
        val codec = audio ?: return
        val info = MediaCodec.BufferInfo()
        val deadline = System.nanoTime() + 1_500_000_000L
        while (System.nanoTime() < deadline) {
            val i = codec.dequeueOutputBuffer(info, if (toEnd) 10_000L else 0L)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { addTrack(false, codec.outputFormat); continue }
            if (i < 0) { if (toEnd) continue else return }
            write(false, codec.getOutputBuffer(i)!!, info)
            codec.releaseOutputBuffer(i, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }

    /** Finishes the file. Call after the engine has stopped drawing into [surface]. Returns false if nothing was saved. */
    fun finish(): Boolean {
        try {
            if (audio != null) synchronized(audioLock) {
                audioEnded = true
                val i = audio.dequeueInputBuffer(200_000)
                if (i >= 0) audio.queueInputBuffer(i, 0, 0, maxOf(0, audioPtsUs), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                drainAudio(true)
            }
        } catch (e: IllegalStateException) { Log.e("OpenDashCam", "Audio did not finish", e) }
        try { video.signalEndOfInputStream(); drainer.join(4_000) } catch (e: Exception) { failed = true; Log.e("OpenDashCam", "Video did not finish", e) }
        val ok = synchronized(lock) {
            releaseHeld((realNanos / 1000 / spec.speed).toLong())
            // Without a sound track (microphone blocked), keep the picture.
            if (videoTrack >= 0 && waiting.isNotEmpty()) waiting.filter { it.first }.forEach { muxer.writeSampleData(videoTrack, it.second, it.third) }
            waiting.clear()
            try { muxer.close(); videoTrack >= 0 } catch (e: Exception) { Log.e("OpenDashCam", "Clip did not close", e); false }
        }
        runCatching { output.close() }
        runCatching { audio?.stop() }; audio?.release()
        runCatching { video.stop() }; video.release(); surface.release()
        if (!ok || file.length() == 0L) file.delete()
        return file.exists()
    }
}
