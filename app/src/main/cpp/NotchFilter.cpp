#include "NotchFilter.h"
#include <cstring>

NotchFilter::NotchFilter(double sampleRate, double notchFreqHz, double bandwidth)
    : mSampleRate(sampleRate)
{
    computeCoeffs(notchFreqHz, bandwidth);
}

void NotchFilter::setFrequency(double notchFreqHz, double bandwidth) {
    computeCoeffs(notchFreqHz, bandwidth);
    // don't reset delay — avoids clicking on live update
}

void NotchFilter::reset() {
    mX1 = mX2 = mY1 = mY2 = 0.0;
}

// Biquad notch design using the Audio EQ Cookbook formulation:
//   H(z) = (1 - 2cos(w0)z^-1 + z^-2) / (1 - 2r*cos(w0)z^-1 + r^2*z^-2)
// We use the direct-form-I difference equation.
void NotchFilter::computeCoeffs(double notchFreqHz, double bandwidth) {
    const double pi = 3.14159265358979323846;
    double w0 = 2.0 * pi * notchFreqHz / mSampleRate;
    // r: pole radius — closer to 1 = narrower notch
    // derived from bandwidth: r = 1 - pi*(BW/fs)
    double r  = 1.0 - pi * (bandwidth / mSampleRate);
    if (r < 0.0) r = 0.0;
    if (r > 0.9999) r = 0.9999;

    double cosW0 = std::cos(w0);

    // Numerator (zeros on unit circle at w0)
    mB0 =  1.0;
    mB1 = -2.0 * cosW0;
    mB2 =  1.0;

    // Denominator (poles pulled inside unit circle by r)
    // a0 = 1 (we normalise everything by a0 = 1)
    mA1 = -2.0 * r * cosW0;
    mA2 =  r * r;

    // Normalise gain to unity at DC: H(1) = (1+B1+B2)/(1+A1+A2)
    double dcNum = mB0 + mB1 + mB2;          // ~0 at notch, ~4 away from it
    double dcDen = 1.0 + mA1 + mA2;
    // Rescale so pass-band gain = 1
    if (std::abs(dcDen) > 1e-10 && std::abs(dcNum) > 1e-10) {
        double scale = dcDen / dcNum;
        mB0 *= scale;
        mB1 *= scale;
        mB2 *= scale;
    }
}

void NotchFilter::process(float* buffer, int numFrames) {
    for (int i = 0; i < numFrames; ++i) {
        double x = static_cast<double>(buffer[i]);
        double y = mB0*x + mB1*mX1 + mB2*mX2
                         - mA1*mY1 - mA2*mY2;
        mX2 = mX1;  mX1 = x;
        mY2 = mY1;  mY1 = y;
        buffer[i] = static_cast<float>(y);
    }
}
