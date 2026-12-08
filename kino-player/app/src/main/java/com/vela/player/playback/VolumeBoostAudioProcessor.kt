package com.vela.player.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/**
 * Real-time PCM audio processor providing:
 * 1. Volume boost up to 200% with a soft peak limiter.
 * 2. Real-time positive/negative audio delay compensation (±2,000 ms).
 */
@OptIn(UnstableApi::class)
class VolumeBoostAndDelayAudioProcessor : BaseAudioProcessor() {

    @Volatile
    private var boostPercent: Int = 100

    @Volatile
    private var nightModeEnabled: Boolean = false

    @Volatile
    private var audioDelayMs: Long = 0L

    private val timing = PcmDelay()
    private val silence = ByteArray(4096)
    private var nightEnvelope: Float = 0.25f

    fun setVolumeBoostPercent(percent: Int) {
        boostPercent = percent.coerceIn(100, 200)
    }

    fun getVolumeBoostPercent(): Int = boostPercent

    fun setNightModeEnabled(enabled: Boolean) {
        nightModeEnabled = enabled
        if (!enabled) nightEnvelope = 0.25f
    }

    fun isNightModeEnabled(): Boolean = nightModeEnabled

    fun setAudioDelayMs(delayMs: Long) {
        audioDelayMs = delayMs.coerceIn(-2_000L, 2_000L)
    }

    fun getAudioDelayMs(): Long = audioDelayMs

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        return inputAudioFormat
    }

    // Media3 builds its processor chain on flush. Stay in the chain at
    // unity so live changes work even if playback began with no effects.
    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val frameSize = inputAudioFormat.bytesPerFrame
        val frames = timing.adjust(
            audioDelayMs, inputAudioFormat.sampleRate, inputBuffer.remaining() / frameSize
        )
        if (frames < 0) {
            inputBuffer.position(inputBuffer.position() - frames * frameSize)
            if (!inputBuffer.hasRemaining()) return
        }
        var padding = frames.coerceAtLeast(0) * frameSize
        val out = replaceOutputBuffer(inputBuffer.remaining() + padding)
        while (padding > 0) {
            val count = minOf(padding, silence.size)
            out.put(silence, 0, count)
            padding -= count
        }
        applyGainAndCopy(inputBuffer, out, boostPercent / 100f)
        out.flip()
    }

    private fun applyGainAndCopy(src: ByteBuffer, dst: ByteBuffer, gain: Float) {
        val night = nightModeEnabled
        if (gain <= 1.001f && !night) {
            dst.put(src)
            return
        }

        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> {
                while (src.remaining() >= 2) {
                    val sample = src.short.toFloat() / 32768f
                    val dynamicGain = if (night) computeNightGain(sample) else 1f
                    val boosted = softLimit(sample * gain * dynamicGain)
                    val outSample = (boosted * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    dst.putShort(outSample)
                }
            }

            C.ENCODING_PCM_FLOAT -> {
                while (src.remaining() >= 4) {
                    val sample = src.float
                    val dynamicGain = if (night) computeNightGain(sample) else 1f
                    dst.putFloat(softLimit(sample * gain * dynamicGain))
                }
            }

            else -> dst.put(src)
        }
    }

    private fun computeNightGain(sample: Float): Float {
        val level = kotlin.math.abs(sample)
        val coeff = if (level > nightEnvelope) 0.015f else 0.0004f
        nightEnvelope += (level - nightEnvelope) * coeff
        return (0.22f / (nightEnvelope + 0.055f)).coerceIn(0.65f, 2.6f)
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        timing.reset()
        nightEnvelope = 0.25f
    }
}
