#include <jni.h>
#include <android/log.h>
#include "AudioEngine.h"
#include "DspProcessor.h"

#define LOG_TAG "MicFilter_JNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// ── Oboe-based engine (used by MainActivity: live listen + recording to file) ──
static AudioEngine* gEngine = nullptr;

// ── Streamless in-place DSP (used by CallDoctorActivity via WebRTC callback) ──
static DspProcessor* gDsp = nullptr;

extern "C" {

// ════════════════════════════════════════════════════════════════════
//  AudioEngineJni — Oboe engine (MainActivity)
// ════════════════════════════════════════════════════════════════════

JNIEXPORT jboolean JNICALL
Java_com_micfilter_app_AudioEngineJni_startEngine(
        JNIEnv* /*env*/, jobject /*obj*/,
        jfloat hpCutoffHz, jfloat lpCutoffHz,
        jfloat notchFreqHz, jfloat gain,
        jint inDeviceId, jint outDeviceId)
{
    if (gEngine == nullptr) gEngine = new AudioEngine();

    bool ok = gEngine->start(
        static_cast<float>(hpCutoffHz),
        static_cast<float>(lpCutoffHz),
        static_cast<float>(notchFreqHz),
        static_cast<float>(gain),
        static_cast<int32_t>(inDeviceId),
        static_cast<int32_t>(outDeviceId));

    LOGI("startEngine(hp=%.0f lp=%.0f notch=%.0f gain=%.1f in=%d out=%d) -> %s",
         (float)hpCutoffHz, (float)lpCutoffHz, (float)notchFreqHz, (float)gain,
         (int)inDeviceId, (int)outDeviceId, ok ? "OK" : "FAIL");
    return static_cast<jboolean>(ok);
}

JNIEXPORT void JNICALL
Java_com_micfilter_app_AudioEngineJni_stopEngine(JNIEnv* /*env*/, jobject /*obj*/)
{
    if (gEngine) { gEngine->stop(); LOGI("stopEngine called"); }
}

JNIEXPORT void JNICALL
Java_com_micfilter_app_AudioEngineJni_setParams(
        JNIEnv* /*env*/, jobject /*obj*/,
        jfloat hpCutoffHz, jfloat lpCutoffHz,
        jfloat notchFreqHz, jfloat gain)
{
    if (gEngine) {
        gEngine->setParams(
            static_cast<float>(hpCutoffHz),
            static_cast<float>(lpCutoffHz),
            static_cast<float>(notchFreqHz),
            static_cast<float>(gain));
    }
}

JNIEXPORT jboolean JNICALL
Java_com_micfilter_app_AudioEngineJni_isRunning(JNIEnv* /*env*/, jobject /*obj*/)
{
    if (gEngine == nullptr) return JNI_FALSE;
    return static_cast<jboolean>(gEngine->isRunning());
}

JNIEXPORT void JNICALL
Java_com_micfilter_app_AudioEngineJni_setRecording(JNIEnv* /*env*/, jobject /*obj*/, jboolean isRec)
{
    if (gEngine) gEngine->setRecording(isRec);
}

JNIEXPORT jint JNICALL
Java_com_micfilter_app_AudioEngineJni_readRecordingData(JNIEnv* env, jobject /*obj*/, jfloatArray outBuffer, jint maxFrames)
{
    if (!gEngine) return 0;
    jfloat* data = env->GetFloatArrayElements(outBuffer, nullptr);
    int copied = gEngine->readRecordingFrame(data, maxFrames);
    env->ReleaseFloatArrayElements(outBuffer, data, 0);
    return copied;
}

JNIEXPORT void JNICALL
Java_com_micfilter_app_AudioEngineJni_setLivePlayback(JNIEnv* /*env*/, jobject /*obj*/, jboolean enabled)
{
    if (gEngine) gEngine->setLivePlayback(enabled);
}

JNIEXPORT jfloat JNICALL
Java_com_micfilter_app_AudioEngineJni_getPeakAmplitude(JNIEnv* /*env*/, jobject /*obj*/)
{
    if (!gEngine) return 0.0f;
    return gEngine->getPeakAmplitude();
}

// ════════════════════════════════════════════════════════════════════
//  CallDspJni — in-place DSP for WebRTC audio callback (CallDoctorActivity)
//  No Oboe streams. No ring buffers. No dual capture.
//  WebRTC delivers raw mic frames → we apply C++ DSP in-place → doctor hears filtered audio.
// ════════════════════════════════════════════════════════════════════

JNIEXPORT void JNICALL
Java_com_micfilter_app_CallDspJni_initDsp(
        JNIEnv* /*env*/, jobject /*obj*/,
        jint sampleRateHz,
        jfloat hpCutoffHz, jfloat lpCutoffHz,
        jfloat gain)
{
    if (gDsp == nullptr) gDsp = new DspProcessor();
    gDsp->initialize(
        static_cast<int>(sampleRateHz),
        static_cast<float>(hpCutoffHz),
        static_cast<float>(lpCutoffHz),
        static_cast<float>(gain));
    LOGI("CallDsp initialized: rate=%d", (int)sampleRateHz);
}

JNIEXPORT void JNICALL
Java_com_micfilter_app_CallDspJni_setDspParams(
        JNIEnv* /*env*/, jobject /*obj*/,
        jfloat hpCutoffHz, jfloat lpCutoffHz,
        jfloat gain)
{
    if (gDsp) {
        gDsp->setParams(
            static_cast<float>(hpCutoffHz),
            static_cast<float>(lpCutoffHz),
            static_cast<float>(gain));
    }
}

/**
 * Process a float[] buffer IN-PLACE — called from StethoscopeAudioProcessor.processAudio()
 * every 10ms on the WebRTC audio thread.
 * Uses GetPrimitiveArrayCritical for zero-copy, lock-free JNI access.
 */
JNIEXPORT void JNICALL
Java_com_micfilter_app_CallDspJni_processDspInPlace(
        JNIEnv* env, jobject /*obj*/,
        jfloatArray buffer, jint numFrames)
{
    if (!gDsp) return;
    // GetPrimitiveArrayCritical: avoids a copy — gives us a direct pointer to the JVM array.
    // We must not call other JNI functions or block between Get/Release.
    jboolean isCopy = JNI_FALSE;
    jfloat* data = static_cast<jfloat*>(
        env->GetPrimitiveArrayCritical(buffer, &isCopy));
    if (!data) return;

    gDsp->processInPlace(data, static_cast<int>(numFrames));

    // JNI_ABORT not needed since we modified in-place and want changes committed
    env->ReleasePrimitiveArrayCritical(buffer, data, 0);
}

JNIEXPORT jfloat JNICALL
Java_com_micfilter_app_CallDspJni_getDspPeak(JNIEnv* /*env*/, jobject /*obj*/)
{
    if (!gDsp) return 0.0f;
    return gDsp->getPeakAmplitude();
}

JNIEXPORT void JNICALL
Java_com_micfilter_app_CallDspJni_destroyDsp(JNIEnv* /*env*/, jobject /*obj*/)
{
    delete gDsp;
    gDsp = nullptr;
    LOGI("CallDsp destroyed");
}

} // extern "C"
