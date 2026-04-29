package com.micfilter.app

class AudioEngineJni {
    /**
     * @param hpCutoffHz   High-pass cutoff in Hz (0 = bypass)
     * @param lpCutoffHz   Low-pass cutoff in Hz
     * @param notchFreqHz  Notch frequency in Hz (0 = bypass)
     * @param gain         Linear amplifier gain (1.0 = unity)
     */
    external fun startEngine(
        hpCutoffHz: Float, lpCutoffHz: Float,
        notchFreqHz: Float, gain: Float,
        inDeviceId: Int, outDeviceId: Int
    ): Boolean

    external fun stopEngine()

    /** Live-update all DSP parameters. */
    external fun setParams(
        hpCutoffHz: Float, lpCutoffHz: Float,
        notchFreqHz: Float, gain: Float
    )

    external fun isRunning(): Boolean

    external fun setRecording(isRec: Boolean)
    external fun readRecordingData(outData: FloatArray, maxFrames: Int): Int
    external fun setLivePlayback(enabled: Boolean)
    
    external fun getPeakAmplitude(): Float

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

        fun nativeErrorMessage(): String = loadError?.message ?: "Unknown native loading failure"
    }
}
