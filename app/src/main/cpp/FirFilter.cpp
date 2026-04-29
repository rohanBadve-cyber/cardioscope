#include "FirFilter.h"
#include <cstring>
#include <stdexcept>
#include <numeric>

// ─── Bessel I0 via series expansion ────────────────────────────────────────
double FirFilter::besselI0(double x) {
    double sum = 1.0;
    double term = 1.0;
    double half_x = x / 2.0;
    for (int k = 1; k <= 25; ++k) {
        term *= (half_x / k);
        term *= (half_x / k);
        sum += term;
        if (term < 1e-15 * sum) break;
    }
    return sum;
}

// ─── Kaiser-windowed sinc design ───────────────────────────────────────────
std::vector<double> FirFilter::designFilter(double cutoffHz, bool isHighPass) const {
    int N = mNumTaps;
    int M = N - 1;                          // filter order
    double fc = cutoffHz / mSampleRate;     // normalised cutoff [0,0.5]
    fc = std::max(1e-6, std::min(fc, 0.4999));

    double I0_beta = besselI0(mBeta);
    std::vector<double> h(N);

    for (int n = 0; n < N; ++n) {
        int idx = n - M / 2;
        // Ideal sinc
        double sinc = (idx == 0) ? 2.0 * fc
                                 : std::sin(2.0 * M_PI * fc * idx) / (M_PI * idx);
        // Kaiser window
        double ratio = 2.0 * n / M - 1.0;          // maps [0,M] -> [-1,1]
        double arg   = mBeta * std::sqrt(1.0 - ratio * ratio);
        double win   = besselI0(arg) / I0_beta;
        h[n] = sinc * win;
    }

    // Normalise so DC gain = 1 (for lowpass)
    double dcGain = std::accumulate(h.begin(), h.end(), 0.0);
    if (std::abs(dcGain) > 1e-10) {
        for (auto& c : h) c /= dcGain;
    }

    // Highpass by spectral inversion: h_hp[n] = delta[n] - h_lp[n]
    if (isHighPass) {
        for (int n = 0; n < N; ++n) {
            h[n] = -h[n];
        }
        h[M / 2] += 1.0;
    }

    return h;
}

// ─── Constructor ───────────────────────────────────────────────────────────
FirFilter::FirFilter(int numTaps, double beta, double sampleRate, double cutoffHz, bool isHighPass)
    : mNumTaps(numTaps), mBeta(beta), mSampleRate(sampleRate), mCutoffHz(cutoffHz), mIsHighPass(isHighPass),
      mDelayIndex(0)
{
    if (numTaps < 1) throw std::invalid_argument("numTaps must be >= 1");
    mDelayLine.assign(numTaps, 0.0f);
    mCoeffs = designFilter(cutoffHz, isHighPass);
}

// ─── setCutoff ─────────────────────────────────────────────────────────────
void FirFilter::setCutoff(double cutoffHz, bool isHighPass) {
    mCutoffHz = cutoffHz;
    mIsHighPass = isHighPass;
    mCoeffs   = designFilter(cutoffHz, isHighPass);
    // Keep delay line intact — no reset so state is continuous
}

// ─── reset ─────────────────────────────────────────────────────────────────
void FirFilter::reset() {
    std::fill(mDelayLine.begin(), mDelayLine.end(), 0.0f);
    mDelayIndex = 0;
}

// ─── process (circular buffer convolution) ─────────────────────────────────
void FirFilter::process(float* buffer, int numFrames) {
    int N   = mNumTaps;
    int idx = mDelayIndex;

    for (int i = 0; i < numFrames; ++i) {
        // Write new sample into circular delay line
        mDelayLine[idx] = buffer[i];

        // Convolve: h[0]*x[n] + h[1]*x[n-1] + ...
        double acc = 0.0;
        int di = idx;
        for (int k = 0; k < N; ++k) {
            acc += mCoeffs[k] * mDelayLine[di];
            if (--di < 0) di = N - 1;
        }

        buffer[i] = static_cast<float>(acc);
        if (++idx >= N) idx = 0;
    }

    mDelayIndex = idx;
}
