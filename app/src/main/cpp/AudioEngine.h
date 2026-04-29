#pragma once

#include <oboe/Oboe.h>
#include "DspProcessor.h"
#include <atomic>
#include <memory>

/**
 * AudioEngine — digital stethoscope processing chain:
 *
 *   Mic → NotchFilter (50/60 Hz hum, optional)
 *       → HP FIR filter (remove low rumble)
 *       → LP FIR filter (remove high-frequency noise)
 *       → Gain (amplifier 1x–20x)
 *       → Speaker
 */
class AudioEngine : public oboe::AudioStreamCallback {
public:
    AudioEngine();
    ~AudioEngine();

    /**
     * @param hpCutoffHz   High-pass cutoff in Hz (0 = bypass)
     * @param lpCutoffHz   Low-pass cutoff in Hz
     * @param notchFreqHz  Notch centre frequency in Hz (0 = bypass)
     * @param gain         Linear gain factor (1.0 = unity, 10.0 = 20 dB)
     */
    bool start(float hpCutoffHz, float lpCutoffHz,
               float notchFreqHz, float gain,
               int32_t inDeviceId, int32_t outDeviceId);
    void stop();

    void setParams(float hpCutoffHz, float lpCutoffHz,
                   float notchFreqHz, float gain);

    bool isRunning() const { return mRunning.load(); }

    void setRecording(bool isRec);
    int readRecordingFrame(float* outBuffer, int maxFrames);
    void setLivePlayback(bool enabled);
    float getPeakAmplitude();

private:
    oboe::DataCallbackResult onAudioReady(
        oboe::AudioStream* stream,
        void* audioData,
        int32_t numFrames) override;

    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;

    oboe::Result openInputStream();
    oboe::Result openOutputStream();
    void closeStreams();

    std::shared_ptr<oboe::AudioStream> mInputStream;
    std::shared_ptr<oboe::AudioStream> mOutputStream;

    // Processing chain
    DspProcessor mDspProcessor;

    // Ring buffer (mic → speaker)
    static constexpr int kRingSize = 16384;
    float mRingBuffer[kRingSize]{};
    std::atomic<int> mWritePos{0};
    std::atomic<int> mReadPos{0};

    // Recording buffer (mic → file recorder)
    static constexpr int kRecSize = 48000 * 5; // 5 seconds
    float mRecBuffer[kRecSize]{};
    std::atomic<int> mRecWritePos{0};
    std::atomic<int> mRecReadPos{0};

    std::atomic<bool> mIsRecording{false};
    std::atomic<bool> mIsLivePlayback{true};
    std::atomic<float> mPeakAmp{0.0f};

    std::atomic<bool> mRunning{false};

    int32_t mInDeviceId {oboe::kUnspecified};
    int32_t mOutDeviceId{oboe::kUnspecified};

    static constexpr int    kSampleRate     = 48000;
    static constexpr int    kChannels       = 1;
    // 192 frames @ 48kHz = exactly 4ms per callback.
    // Matching this on both streams means ring-buffer write/read are always in sync.
    static constexpr int    kCallbackFrames = 192;
    static constexpr int    kNumTaps        = 201;
    static constexpr double kBeta           = 8.6;
};
