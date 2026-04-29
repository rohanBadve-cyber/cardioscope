package com.micfilter.app

import android.util.Log
import io.livekit.android.audio.AudioProcessorInterface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Intercepts every WebRTC mic audio frame (10ms) and applies C++ IIR Butterworth
 * filters (HP + LP + Gain) in-place before the audio is sent to the doctor.
 *
 * IMPORTANT: For this to work cleanly, WebRTC's own processing must be disabled
 * (noiseSuppression=false, echoCancellation=false, autoGainControl=false) in
 * LocalAudioTrackOptions — otherwise WebRTC's NS will remove heart sounds thinking
 * they are background noise, and AGC will fight our gain, creating the "radio" sound.
 *
 * Architecture:
 *  WebRTC captures raw mic (single source, no Oboe conflict)
 *       ↓ processAudio() — every 10ms
 *       ↓ int16 PCM → float[]
 *       ↓ C++: DC block → 4th-order HP IIR → 4th-order LP IIR → Gain + soft-clip
 *       ↓ float[] → int16 PCM back into buffer
 *       ↓ WebRTC encodes → network → Doctor
 *
 * Why IIR over the FIR used in MainActivity:
 *  - FIR (101 taps) has 50-sample group delay → smears heart sound transients
 *  - IIR biquad has < 2 sample equivalent delay → heart sounds stay crisp
 *  - Coefficient update with old FIR state = corruption noise → not an issue with IIR
 */
class StethoscopeAudioProcessor : AudioProcessorInterface {

    companion object {
        private const val TAG = "StethoscopeProc"

        // Default cardiac preset — matches the slider default on the filter panel
        const val DEFAULT_HP    = 20f      // Hz — removes rumble, keeps heart sounds
        const val DEFAULT_LP    = 500f     // Hz — cardiac range (S1/S2 sounds)
        const val DEFAULT_GAIN  = 2.0f     // 2x = +6dB, gentler than 3x to avoid distortion
    }

    private val dsp = CallDspJni()

    // Scratch buffer for float conversion — sized lazily in initializeAudioProcessing()
    private var floatBuf = FloatArray(0)

    // Called ONCE by LiveKit when the audio pipeline is created
    override fun initializeAudioProcessing(sampleRateHz: Int, numChannels: Int) {
        Log.i(TAG, "Init: ${sampleRateHz}Hz, $numChannels ch")

        // Pre-allocate: WebRTC always delivers 10ms frames (e.g. 160 samples @ 16kHz)
        val maxFrames = (sampleRateHz / 100) * numChannels + 16 // small safety margin
        floatBuf = FloatArray(maxFrames)

        // Initialize the C++ DSP with the actual WebRTC sample rate
        dsp.initDsp(sampleRateHz, DEFAULT_HP, DEFAULT_LP, DEFAULT_GAIN)
    }

    // Called if WebRTC changes sample rate mid-session (rare but should be handled)
    override fun resetAudioProcessing(newRate: Int) {
        Log.i(TAG, "Reset: ${newRate}Hz")
        dsp.initDsp(newRate, DEFAULT_HP, DEFAULT_LP, DEFAULT_GAIN)
        val maxFrames = (newRate / 100) + 16
        floatBuf = FloatArray(maxFrames)
    }

    override fun isEnabled(): Boolean = true
    override fun getName(): String = "StethoscopeIIR"

    /**
     * HOT PATH — called every 10ms on the WebRTC audio thread.
     *
     * Buffer format: signed int16, little-endian, mono, [numFrames] samples.
     *
     * We convert to float, run C++ DSP, and convert back.
     * GetPrimitiveArrayCritical in the JNI layer ensures zero buffer copying.
     */
    override fun processAudio(numBands: Int, numFrames: Int, buffer: ByteBuffer) {
        if (numFrames <= 0) return

        // Grow scratch buffer if needed (shouldn't happen after first init)
        if (floatBuf.size < numFrames) floatBuf = FloatArray(numFrames + 16)

        // ── int16 little-endian → float32 [-1, +1] ───────────────────────────
        buffer.rewind()
        val shorts = buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        for (i in 0 until numFrames) {
            floatBuf[i] = shorts.get(i) * (1f / 32768f)
        }

        // ── C++ DSP: DC block → HP → LP → Gain → soft-clip ──────────────────
        // Uses GetPrimitiveArrayCritical internally — no buffer copy, < 5µs overhead
        dsp.processDspInPlace(floatBuf, numFrames)

        // ── float32 → int16 little-endian back into the ByteBuffer ───────────
        buffer.rewind()
        val shortsOut = buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        for (i in 0 until numFrames) {
            shortsOut.put(i, (floatBuf[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort())
        }
    }

    /**
     * Push new filter params from the UI thread.
     * Thread-safe — C++ stores to atomics, read by audio thread at next frame boundary.
     * No mutex in the audio callback path.
     */
    fun setParams(hpHz: Float, lpHz: Float, gain: Float) {
        dsp.setDspParams(hpHz, lpHz, gain)
    }

    /** Release native resources — call from onDestroy(). */
    fun destroy() = dsp.destroyDsp()
}
