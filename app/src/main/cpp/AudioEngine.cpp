#include "AudioEngine.h"
#include <android/log.h>
#include <cstring>
#include <algorithm>
#include <cmath>

#define LOG_TAG "AudioEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

AudioEngine::AudioEngine()  = default;
AudioEngine::~AudioEngine() { stop(); }

// ─── start ─────────────────────────────────────────────────────────────────
bool AudioEngine::start(float hpCutoffHz, float lpCutoffHz,
                        float notchFreqHz, float gain,
                        int32_t inDeviceId, int32_t outDeviceId)
{
    if (mRunning.load()) return true;

    mInDeviceId  = inDeviceId;
    mOutDeviceId = outDeviceId;

    mDspProcessor.initialize(kSampleRate, hpCutoffHz, lpCutoffHz, gain);

    mWritePos.store(0);
    mReadPos.store(0);

    if (openInputStream() != oboe::Result::OK) {
        LOGE("Failed to open input stream");
        return false;
    }
    if (openOutputStream() != oboe::Result::OK) {
        LOGE("Failed to open output stream");
        closeStreams();
        return false;
    }

    mInputStream->requestStart();
    mOutputStream->requestStart();
    mRunning.store(true);

    LOGI("Engine started — HP=%.0f LP=%.0f Notch=%.0f Gain=%.1f",
         hpCutoffHz, lpCutoffHz, notchFreqHz, gain);
    return true;
}

// ─── stop ──────────────────────────────────────────────────────────────────
void AudioEngine::stop() {
    if (!mRunning.load()) return;
    mRunning.store(false);
    closeStreams();
    LOGI("Engine stopped");
}

// ─── setParams ─────────────────────────────────────────────────────────────
void AudioEngine::setParams(float hpCutoffHz, float lpCutoffHz,
                            float notchFreqHz, float gain)
{
    mDspProcessor.setParams(hpCutoffHz, lpCutoffHz, gain);

    LOGI("Params updated — HP=%.0f LP=%.0f Notch=%.0f Gain=%.1f",
         hpCutoffHz, lpCutoffHz, notchFreqHz, gain);
}

// ─── Recording API ─────────────────────────────────────────────────────────
void AudioEngine::setRecording(bool isRec) {
    mIsRecording.store(isRec);
    if (isRec) {
        mRecWritePos.store(0);
        mRecReadPos.store(0);
    }
}

int AudioEngine::readRecordingFrame(float* outBuffer, int maxFrames) {
    int writePos = mRecWritePos.load(std::memory_order_acquire);
    int readPos = mRecReadPos.load(std::memory_order_relaxed);
    int framesCopied = 0;
    while(readPos != writePos && framesCopied < maxFrames) {
        outBuffer[framesCopied++] = mRecBuffer[readPos];
        readPos = (readPos + 1) % kRecSize;
    }
    mRecReadPos.store(readPos, std::memory_order_release);
    return framesCopied;
}

void AudioEngine::setLivePlayback(bool enabled) {
    mIsLivePlayback.store(enabled);
}

float AudioEngine::getPeakAmplitude() {
    return mPeakAmp.exchange(0.0f, std::memory_order_relaxed);
}

// ─── openInputStream ───────────────────────────────────────────────────────
oboe::Result AudioEngine::openInputStream() {
    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Input)
           ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
           // Exclusive: gives us a dedicated HAL path — consistent callback size,
           // no sharing overhead, lower jitter. Falls back to Shared automatically.
           ->setSharingMode(oboe::SharingMode::Exclusive)
           ->setFormat(oboe::AudioFormat::Float)
           ->setChannelCount(kChannels)
           ->setSampleRate(kSampleRate)
           ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
           // *** CRITICAL for stethoscope ***
           // Unprocessed bypasses Android's AGC, noise suppression, and echo
           // cancellation — all of which destroy heart sound dynamics.
           ->setInputPreset(oboe::InputPreset::Unprocessed)
           // Request ~4ms per callback. Oboe may round up to hardware burst size.
           ->setFramesPerCallback(kCallbackFrames)
           ->setCallback(this)
           ->setDeviceId(mInDeviceId)
           ->setUsage(oboe::Usage::Media);

    oboe::Result result = builder.openStream(mInputStream);
    if (result != oboe::Result::OK)
        LOGE("Input stream failed: %s", oboe::convertToText(result));
    return result;
}

// ─── openOutputStream ──────────────────────────────────────────────────────
oboe::Result AudioEngine::openOutputStream() {
    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output)
           ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
           // Exclusive output: paired with Exclusive input keeps both callbacks
           // at the same hardware burst size — eliminates ring-buffer timing mismatch.
           ->setSharingMode(oboe::SharingMode::Exclusive)
           ->setFormat(oboe::AudioFormat::Float)
           ->setChannelCount(kChannels)
           ->setSampleRate(kSampleRate)
           ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
           ->setFramesPerCallback(kCallbackFrames)
           ->setCallback(this)
           ->setDeviceId(mOutDeviceId)
           ->setUsage(oboe::Usage::Media);

    oboe::Result result = builder.openStream(mOutputStream);
    if (result != oboe::Result::OK)
        LOGE("Output stream failed: %s", oboe::convertToText(result));
    return result;
}

// ─── closeStreams ───────────────────────────────────────────────────────────
void AudioEngine::closeStreams() {
    if (mInputStream)  { mInputStream->requestStop();  mInputStream->close();  mInputStream.reset();  }
    if (mOutputStream) { mOutputStream->requestStop(); mOutputStream->close(); mOutputStream.reset(); }
}

// ─── onAudioReady ──────────────────────────────────────────────────────────
oboe::DataCallbackResult AudioEngine::onAudioReady(
        oboe::AudioStream* stream,
        void* audioData,
        int32_t numFrames)
{
    auto* data = static_cast<float*>(audioData);

    if (stream == mInputStream.get()) {
        static float tmp[4096];
        int frames = std::min(numFrames, 4096);
        std::memcpy(tmp, data, frames * sizeof(float));

        // Instantly process audio in-place via the 8th-order IIR DspProcessor
        mDspProcessor.processInPlace(tmp, frames);
        
        // Grab the peak amp calculated directly inside DspProcessor
        float currentMax = mDspProcessor.getPeakAmplitude();
        float existingPeak = mPeakAmp.load(std::memory_order_relaxed);
        if (currentMax > existingPeak) {
            mPeakAmp.store(currentMax, std::memory_order_relaxed);
        }

        // Push to ring buffer for speaker
        int writePos = mWritePos.load(std::memory_order_relaxed);
        for (int i = 0; i < frames; ++i) {
            mRingBuffer[writePos] = tmp[i];
            writePos = (writePos + 1) % kRingSize;
        }
        mWritePos.store(writePos, std::memory_order_release);

        // Push to recording buffer if active
        if (mIsRecording.load(std::memory_order_relaxed)) {
            int recWritePos = mRecWritePos.load(std::memory_order_relaxed);
            for (int i = 0; i < frames; ++i) {
                mRecBuffer[recWritePos] = tmp[i];
                recWritePos = (recWritePos + 1) % kRecSize;
            }
            mRecWritePos.store(recWritePos, std::memory_order_release);
        }

    } else if (stream == mOutputStream.get()) {
        if (!mIsLivePlayback.load(std::memory_order_relaxed)) {
            // Mute speaker completely
            std::memset(data, 0, numFrames * sizeof(float));
            // Keep draining the read pointer to prevent lag when toggle happens
            int writePos = mWritePos.load(std::memory_order_acquire);
            mReadPos.store(writePos, std::memory_order_release);
        } else {
            int writePos = mWritePos.load(std::memory_order_acquire);
            int readPos  = mReadPos.load(std::memory_order_relaxed);
            for (int i = 0; i < numFrames; ++i) {
                if (readPos != writePos) {
                    data[i] = mRingBuffer[readPos];
                    readPos = (readPos + 1) % kRingSize;
                } else {
                    data[i] = 0.0f;
                }
            }
            mReadPos.store(readPos, std::memory_order_release);
        }
    }

    return oboe::DataCallbackResult::Continue;
}

// ─── onErrorAfterClose ─────────────────────────────────────────────────────
void AudioEngine::onErrorAfterClose(oboe::AudioStream* /*s*/, oboe::Result error) {
    LOGE("Stream error: %s — restarting", oboe::convertToText(error));
    if (mRunning.load()) {
        closeStreams();
        openInputStream();
        openOutputStream();
        if (mInputStream)  mInputStream->requestStart();
        if (mOutputStream) mOutputStream->requestStart();
    }
}
