#pragma once

#include <vector>
#include <cmath>
#include <algorithm>

/**
 * Linear-phase FIR low-pass filter using Kaiser window.
 * Uses a circular delay line that persists state across audio callbacks
 * to prevent clicking/clipping between buffer boundaries.
 */
class FirFilter {
public:
    /**
     * Construct a Kaiser-windowed FIR low-pass filter.
     * @param numTaps   Number of filter taps (must be odd for linear phase, e.g. 201)
     * @param beta      Kaiser window shape parameter (8.6 = ~80dB stopband attenuation)
     * @param sampleRate  Audio sample rate in Hz
     * @param cutoffHz   Initial cutoff frequency in Hz
     */
    FirFilter(int numTaps, double beta, double sampleRate, double cutoffHz, bool isHighPass = false);

    /**
     * Update the cutoff frequency and/or filter type and recompute coefficients.
     * Thread-safe: atomically swaps coefficient buffer.
     * @param cutoffHz  New cutoff frequency in Hz
     * @param isHighPass   True to use a High-Pass filter, false for Low-Pass
     */
    void setCutoff(double cutoffHz, bool isHighPass);

    /**
     * Process a block of mono float samples in-place.
     * The circular delay line maintains state between calls.
     * @param buffer  Pointer to interleaved float samples
     * @param numFrames  Number of frames to process
     */
    void process(float* buffer, int numFrames);

    /**
     * Reset the internal delay line to zero (clears state).
     */
    void reset();

private:
    int mNumTaps;
    double mBeta;
    double mSampleRate;
    double mCutoffHz;
    bool mIsHighPass;

    std::vector<double> mCoeffs;      // FIR coefficients
    std::vector<float>  mDelayLine;   // Circular delay buffer
    int mDelayIndex;                   // Current write position in delay line

    // Modified Bessel function I0 for Kaiser window
    static double besselI0(double x);

    // Compute Kaiser-windowed sinc coefficients for given cutoff
    std::vector<double> designFilter(double cutoffHz, bool isHighPass) const;
};
