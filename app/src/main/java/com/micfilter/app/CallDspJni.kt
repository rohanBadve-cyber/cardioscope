package com.micfilter.app

/**
 * JNI bridge for the in-place DSP processor used during video calls.
 *
 * Unlike AudioEngineJni (which runs Oboe streams), this class has NO audio streams.
 * It only applies the C++ DSP filter chain directly to float buffers provided by
 * the WebRTC audio callback — achieving zero extra latency.
 */
class CallDspJni {

    /**
     * Initialize the DSP filter chain for the given sample rate.
     * Must be called from [initializeAudioProcessing] before any [processDspInPlace] calls.
     */
    external fun initDsp(
        sampleRateHz: Int,
        hpCutoffHz: Float,
        lpCutoffHz: Float,
        gain: Float
    )

    /**
     * Update filter parameters live (e.g. when the user moves a slider).
     * Thread-safe — safe to call from the UI thread while [processDspInPlace]
     * is running on the WebRTC audio thread.
     */
    external fun setDspParams(
        hpCutoffHz: Float,
        lpCutoffHz: Float,
        gain: Float
    )

    /**
     * Apply the DSP chain in-place on [buffer] (float32 PCM, [numFrames] samples).
     * Called every 10ms from the WebRTC audio thread.
     * Uses GetPrimitiveArrayCritical internally — no buffer copy, minimal JNI overhead.
     */
    external fun processDspInPlace(buffer: FloatArray, numFrames: Int)

    /** Returns and resets the peak amplitude since the last call (for visualizer). */
    external fun getDspPeak(): Float

    /** Release native memory. Call from onDestroy(). */
    external fun destroyDsp()

    companion object {
        @Volatile
        private var loadError: Throwable? = null

        init {
            try {
                System.loadLibrary("micfilter")
            } catch (t: Throwable) {
                loadError = t
            }
        }

        fun isNativeAvailable(): Boolean = loadError == null
    }
}
