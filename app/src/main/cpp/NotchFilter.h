#pragma once
#include <cmath>

/**
 * 2nd-order IIR biquad notch filter.
 * Efficiently removes a narrow band (e.g. 50/60 Hz power-line hum).
 * Much cheaper than a FIR notch — only 5 multiplies per sample.
 */
class NotchFilter {
public:
    /**
     * @param sampleRate   Audio sample rate in Hz
     * @param notchFreqHz  Centre frequency to attenuate (e.g. 50 or 60)
     * @param bandwidth    -3dB bandwidth in Hz (default 4 Hz — very narrow)
     */
    NotchFilter(double sampleRate, double notchFreqHz, double bandwidth = 4.0);

    void setFrequency(double notchFreqHz, double bandwidth = 4.0);
    void process(float* buffer, int numFrames);
    void reset();

private:
    double mSampleRate;
    // Biquad coefficients (normalised: a0 = 1)
    double mB0, mB1, mB2;
    double mA1, mA2;
    // Delay elements
    double mX1{0}, mX2{0}, mY1{0}, mY2{0};

    void computeCoeffs(double notchFreqHz, double bandwidth);
};
