#include "DspProcessor.h"
#include <android/log.h>
#include <algorithm>
#include <cmath>

#define TAG "DspProcessor"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  TAG, __VA_ARGS__)

// ─── Constructor ──────────────────────────────────────────────────────────────
// Explicitly init ALL 8 biquad stages to pass-through.
// Previously only 2 HP + 2 LP were initialised — stages [2] and [3] had
// undefined coefficients until buildFilters() ran, risking one callback of garbage.
DspProcessor::DspProcessor() {
    for (int i = 0; i < 4; i++) {
        mHp[i].setPassThrough();
        mLp[i].setPassThrough();
    }
}

// ─── initialize ───────────────────────────────────────────────────────────────
void DspProcessor::initialize(int sampleRateHz, float hpHz, float lpHz, float gainLinear) {
    mSampleRate = sampleRateHz;

    // DC blocker pole: R = 1 - 2π*fc/fs, fc ≈ 2 Hz
    mDcR = 1.0 - (2.0 * M_PI * 2.0 / sampleRateHz);
    mDcX = 0.f;
    mDcY = 0.0;

    // Reset all 8 biquad delay-line states
    for (int i = 0; i < 4; i++) {
        mHp[i].s1 = mHp[i].s2 = 0.0;
        mLp[i].s1 = mLp[i].s2 = 0.0;
    }

    mGain       = gainLinear;
    mGainSmooth = gainLinear;  // Start at target — skip the initial ramp
    mGateSmooth = 1.0f;        // Gate fully open at startup

    mPendingHp.store(hpHz,        std::memory_order_relaxed);
    mPendingLp.store(lpHz,        std::memory_order_relaxed);
    mPendingGain.store(gainLinear, std::memory_order_relaxed);
    mParamsDirty.store(false,     std::memory_order_relaxed);

    buildFilters(hpHz, lpHz);

    LOGI("initialized: rate=%d hp=%.0f lp=%.0f gain=%.2f", sampleRateHz, hpHz, lpHz, gainLinear);
}

// ─── setParams ────────────────────────────────────────────────────────────────
void DspProcessor::setParams(float hpHz, float lpHz, float gainLinear) {
    mPendingHp.store(hpHz,         std::memory_order_relaxed);
    mPendingLp.store(lpHz,         std::memory_order_relaxed);
    mPendingGain.store(gainLinear,  std::memory_order_relaxed);
    mParamsDirty.store(true,       std::memory_order_release);
}

// ─── applyPendingParams ───────────────────────────────────────────────────────
void DspProcessor::applyPendingParams() noexcept {
    const float hpHz = mPendingHp.load(std::memory_order_relaxed);
    const float lpHz = mPendingLp.load(std::memory_order_relaxed);
    mGain = mPendingGain.load(std::memory_order_relaxed);
    mParamsDirty.store(false, std::memory_order_release);
    buildFilters(hpHz, lpHz);
    // mGainSmooth continues per-sample ramping toward the new mGain —
    // filter coefficient change is instant but gain is click-free.
}

// ─── buildFilters ─────────────────────────────────────────────────────────────
void DspProcessor::buildFilters(float hpHz, float lpHz) noexcept {
    const double fs      = static_cast<double>(mSampleRate);
    const double nyquist = fs * 0.45;
    const double hp = std::max(1.0,       std::min((double)hpHz, nyquist * 0.5));
    const double lp = std::max(hp + 10.0, std::min((double)lpHz, nyquist));

    // 8th-order Butterworth HIGH-PASS — 4 cascaded biquad stages
    mHpActive = (hpHz > 1.0f);
    if (mHpActive) {
        mHp[0].setHighPass(hp, fs, kQ1);
        mHp[1].setHighPass(hp, fs, kQ2);
        mHp[2].setHighPass(hp, fs, kQ3);
        mHp[3].setHighPass(hp, fs, kQ4);
    } else {
        for (int i = 0; i < 4; i++) mHp[i].setPassThrough();
    }

    // 8th-order Butterworth LOW-PASS — 4 cascaded biquad stages
    mLp[0].setLowPass(lp, fs, kQ1);
    mLp[1].setLowPass(lp, fs, kQ2);
    mLp[2].setLowPass(lp, fs, kQ3);
    mLp[3].setLowPass(lp, fs, kQ4);

    LOGI("filters built: hp=%.0f(%s) lp=%.0f gain=%.2f",
         hp, mHpActive ? "ON" : "bypass", lp, mGain);
}

// ─── processInPlace ───────────────────────────────────────────────────────────
// Full DSP chain — called every ~4ms from Oboe audio callback.
// HOT PATH: no malloc, no locks, no system calls.
void DspProcessor::processInPlace(float* data, int numFrames) noexcept {

    // Apply any pending param update from the UI thread (lock-free)
    if (mParamsDirty.load(std::memory_order_acquire)) {
        applyPendingParams();
    }

    // ── 1) DC Blocker ────────────────────────────────────────────────────────
    // Removes mic DC bias and ultraslow drift BEFORE the bandpass.
    // y[n] = x[n] - x[n-1] + R*y[n-1]   (highpass at ~2 Hz)
    for (int i = 0; i < numFrames; ++i) {
        const float x = data[i];
        mDcY  = x - mDcX + mDcR * mDcY;
        mDcX  = x;
        data[i] = static_cast<float>(mDcY);
    }

    // ── 2) 8th-order High-Pass ───────────────────────────────────────────────
    // Removes body rumble, mechanical noise, breathing below the HP cutoff.
    if (mHpActive) {
        for (int i = 0; i < numFrames; ++i) data[i] = mHp[0].tick(data[i]);
        for (int i = 0; i < numFrames; ++i) data[i] = mHp[1].tick(data[i]);
        for (int i = 0; i < numFrames; ++i) data[i] = mHp[2].tick(data[i]);
        for (int i = 0; i < numFrames; ++i) data[i] = mHp[3].tick(data[i]);
    }

    // ── 3) 8th-order Low-Pass ────────────────────────────────────────────────
    // Bandlimits to the cardiac range, rejects all high-frequency hiss.
    for (int i = 0; i < numFrames; ++i) data[i] = mLp[0].tick(data[i]);
    for (int i = 0; i < numFrames; ++i) data[i] = mLp[1].tick(data[i]);
    for (int i = 0; i < numFrames; ++i) data[i] = mLp[2].tick(data[i]);
    for (int i = 0; i < numFrames; ++i) data[i] = mLp[3].tick(data[i]);

    // ── 4) RMS Noise Gate ────────────────────────────────────────────────────
    // Kills background hiss during silence between heartbeats.
    // Threshold: -55 dBFS ≈ 0.00178 RMS. Hysteresis close at -60 dBFS ≈ 0.001.
    // Attack coeff 0.9  → ~1 buffer to open  (~4ms) — heart sounds snap through
    // Release coeff 0.02 → ~50 buffers to close (~200ms) — avoids choppy tail
    {
        float sumSq = 0.f;
        for (int i = 0; i < numFrames; ++i) sumSq += data[i] * data[i];
        const float rms = std::sqrt(sumSq / static_cast<float>(numFrames));

        const float gateTarget = (rms > 0.00178f) ? 1.0f : 0.0f;
        const float coeff      = (gateTarget > mGateSmooth) ? 0.9f : 0.02f;
        mGateSmooth += coeff * (gateTarget - mGateSmooth);
    }

    // ── 5) Gain ramp + soft-clip ─────────────────────────────────────────────
    // Per-sample gain smoothing eliminates the click when gain changes mid-stream.
    // kGainRamp = 0.002 / sample → ~24ms transition at 48kHz (imperceptible).
    //
    // Soft-clip raised from 0.85 → 0.97: heart sounds are typically quiet;
    // the old threshold was distorting every frame at moderate gain.
    // tanh Padé approximant is used above 0.97 to prevent hard digital clipping.
    constexpr float kGainRamp    = 0.002f;
    constexpr float kClipKnee    = 0.97f;
    constexpr float kClipHeadroom = 1.0f - kClipKnee; // 0.03

    float peak = 0.f;
    for (int i = 0; i < numFrames; ++i) {
        // Ramp gain toward target
        mGainSmooth += kGainRamp * (mGain - mGainSmooth);

        float s = data[i] * mGainSmooth * mGateSmooth;

        // Soft-clip via Padé tanh above knee
        const float abs_s = s < 0.f ? -s : s;
        if (abs_s > kClipKnee) {
            const float sign  = (s > 0.f) ? 1.f : -1.f;
            const float over  = (abs_s - kClipKnee) / kClipHeadroom;
            const float over2 = over * over;
            const float th    = over * (27.f + over2) / (27.f + 9.f * over2);
            s = sign * (kClipKnee + kClipHeadroom * th);
        }

        const float abs_out = s < 0.f ? -s : s;
        if (abs_out > peak) peak = abs_out;
        data[i] = s;
    }

    // Update peak meter (for waveform visualiser)
    float existing = mPeak.load(std::memory_order_relaxed);
    if (peak > existing) mPeak.store(peak, std::memory_order_relaxed);
}

// ─── getPeakAmplitude ─────────────────────────────────────────────────────────
float DspProcessor::getPeakAmplitude() noexcept {
    return mPeak.exchange(0.f, std::memory_order_relaxed);
}
