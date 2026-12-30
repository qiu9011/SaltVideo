@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.salt.video

import android.content.Context
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.*
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

internal fun localMp4(url: String, title: String) =
    title.endsWith(".mp4", ignoreCase = true) && isMediaVideo(url)

internal fun stereoAacLc(mime: String?, codec: String?, channels: Int, sampleRate: Int, protected: Boolean) =
    !protected && mime == MimeTypes.AUDIO_AAC && codec == "mp4a.40.2" &&
        channels == 2 && (sampleRate == 44100 || sampleRate == 48000)

private fun Format.stereoAac() = stereoAacLc(sampleMimeType, codecs, channelCount, sampleRate,
    drmInitData != null || cryptoType != C.CRYPTO_TYPE_NONE)

internal class LocalAacSelection {
    @Volatile private var retrying = false

    fun preferFfmpeg(platform: Int, passthrough: Boolean, ffmpeg: () -> Int): Boolean =
        !retrying && !passthrough && RendererCapabilities.getFormatSupport(platform) == C.FORMAT_HANDLED &&
            RendererCapabilities.getHardwareAccelerationSupport(platform) != RendererCapabilities.HARDWARE_ACCELERATION_SUPPORTED &&
            RendererCapabilities.getFormatSupport(ffmpeg()) == C.FORMAT_HANDLED

    fun retry(renderer: String?): Boolean {
        if (retrying || renderer != "FfmpegAudioRenderer") return false
        retrying = true
        return true
    }
}

// Keep platform priority for hardware codecs and direct output. Only redirect
// a software AAC decoder when the bundled renderer can actually play this track.
internal class LocalAacRenderers(context: Context) : DefaultRenderersFactory(context) {
    private val selection = LocalAacSelection()

    override fun buildAudioRenderers(
        context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean, audioSink: AudioSink, eventHandler: Handler,
        eventListener: AudioRendererEventListener, out: ArrayList<Renderer>
    ) {
        super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector,
            enableDecoderFallback, audioSink, eventHandler, eventListener, out)
        val index = out.indexOfFirst { it is MediaCodecAudioRenderer }
        if (index < 0) return
        val software = out.firstOrNull { it is FfmpegAudioRenderer }?.capabilities ?: return
        val platform = out[index].capabilities
        val choice = object : RendererCapabilities by platform {
            override fun supportsFormat(format: Format): Int {
                val support = platform.supportsFormat(format)
                if (!format.stereoAac()) return support
                val redirect = selection.preferFfmpeg(support, audioSink.supportsFormat(format)) {
                    software.supportsFormat(format)
                }
                if (!redirect) return support
                return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
            }
        }
        out[index] = object : ForwardingRenderer(out[index]) {
            override fun getCapabilities() = choice
        }
    }

    fun retryWithPlatform(error: ExoPlaybackException) =
        error.type == ExoPlaybackException.TYPE_RENDERER && error.rendererFormat?.stereoAac() == true &&
            selection.retry(error.rendererName)
}
