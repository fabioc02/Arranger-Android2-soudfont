#include <jni.h>
#include "OboeAudioEngine.h"
#include "YamahaArrangerEngine.h"
#include "MultiArrangerEngines.h"
#include <memory>

static std::unique_ptr<arranger::OboeAudioEngine> gEngine;

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeInit(
    JNIEnv *env,
    jobject /* this */,
    jint sampleRate,
    jint framesPerBurst) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    return gEngine->start(sampleRate, framesPerBurst) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeStart(
    JNIEnv *env,
    jobject /* this */) {
    if (gEngine) {
        return gEngine->start() ? JNI_TRUE : JNI_FALSE;
    }
    return JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeStop(
    JNIEnv *env,
    jobject /* this */) {
    if (gEngine) {
        gEngine->stop();
    }
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeSetMaxPolyphony(
    JNIEnv *env,
    jobject /* this */,
    jint polyphony) {
    if (gEngine) {
        gEngine->getSynthCore().setMaxPolyphony(polyphony);
    }
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeNoteOn(
    JNIEnv *env,
    jobject /* this */,
    jint channel,
    jint note,
    jint velocity) {
    if (gEngine) {
        gEngine->getSynthCore().noteOn(channel, note, velocity);
    }
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeNoteOff(
    JNIEnv *env,
    jobject /* this */,
    jint channel,
    jint note) {
    if (gEngine) {
        gEngine->getSynthCore().noteOff(channel, note);
    }
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeControlChange(
    JNIEnv *env,
    jobject /* this */,
    jint channel,
    jint controller,
    jint value) {
    if (gEngine) {
        gEngine->getSynthCore().controlChange(channel, controller, value);
    }
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativePitchBend(
    JNIEnv *env,
    jobject /* this */,
    jint channel,
    jint value) {
    if (gEngine) {
        gEngine->getSynthCore().pitchBend(channel, value);
    }
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeProgramChange(
    JNIEnv *env,
    jobject /* this */,
    jint channel,
    jint program) {
    if (gEngine) {
        gEngine->getSynthCore().programChange(channel, program);
    }
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeAllNotesOff(
    JNIEnv *env,
    jobject /* this */,
    jint channel) {
    if (gEngine) {
        gEngine->getSynthCore().allNotesOff(channel);
    }
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeRegisterSample(
    JNIEnv *env,
    jobject /* this */,
    jint sampleId,
    jfloatArray pcmData,
    jint stereoType,
    jint sampleRate,
    jint rootKey,
    jint tuningCents,
    jint loopStart,
    jint loopEnd,
    jboolean isLooped) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    if (pcmData == nullptr) return;

    if (gEngine->getSynthCore().hasSample(sampleId)) {
        return; // Already in C++ sampleLibrary_, skip JNI array copy!
    }

    jsize len = env->GetArrayLength(pcmData);
    if (len <= 0) return;

    jfloat *elements = env->GetFloatArrayElements(pcmData, nullptr);
    if (elements != nullptr) {
        gEngine->getSynthCore().registerSample(
            sampleId, elements, len, stereoType,
            sampleRate, rootKey, tuningCents,
            loopStart, loopEnd, isLooped == JNI_TRUE);
        env->ReleaseFloatArrayElements(pcmData, elements, JNI_ABORT);
    }
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeClearChannelZones(
    JNIEnv *env,
    jobject /* this */,
    jint channel) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    gEngine->getSynthCore().clearChannelZones(channel);
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeBeginChannelZones(
    JNIEnv *env,
    jobject /* this */,
    jint channel) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    gEngine->getSynthCore().beginChannelZones(channel);
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeCommitChannelZones(
    JNIEnv *env,
    jobject /* this */,
    jint channel,
    jboolean isDrum) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    gEngine->getSynthCore().commitChannelZones(channel, isDrum == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativePruneUnusedSamples(
    JNIEnv *env,
    jobject /* this */) {
    if (gEngine) {
        gEngine->getSynthCore().pruneUnusedSamples();
    }
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeAddChannelZone(
    JNIEnv *env,
    jobject /* this */,
    jint channel,
    jint lowKey,
    jint highKey,
    jint lowVel,
    jint highVel,
    jint rootKey,
    jint fineTune,
    jint coarseTune,
    jfloat pan,
    jint sampleId,
    jint loopMode,
    jfloat attackSec,
    jfloat decaySec,
    jfloat sustainLevel,
    jfloat releaseSec,
    jboolean isDrum,
    jfloat attenuationDb,
    jfloat filterCutoffHz,
    jint exclusiveClass) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    gEngine->getSynthCore().addChannelZone(
        channel, lowKey, highKey, lowVel, highVel,
        rootKey, fineTune, coarseTune, pan,
        sampleId, loopMode,
        attackSec, decaySec, sustainLevel, releaseSec,
        isDrum == JNI_TRUE,
        attenuationDb, filterCutoffHz, exclusiveClass
    );
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeClearAllSamples(
    JNIEnv *env,
    jobject /* this */) {
    if (gEngine) {
        gEngine->getSynthCore().clearAllSamples();
    }
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeSetDrumKeyTuning(
    JNIEnv *env,
    jobject /* this */,
    jint note,
    jint pitchCoarse,
    jint pitchFine,
    jint level,
    jint pan,
    jint reverb,
    jint chorus) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    gEngine->getSynthCore().setDrumKeyTuning(note, pitchCoarse, pitchFine, level, pan, reverb, chorus);
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeResetDrumTuning(
    JNIEnv *env,
    jobject /* this */) {
    if (gEngine) {
        gEngine->getSynthCore().resetDrumTuning();
    }
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeSetDrumRoundRobinEnabled(
    JNIEnv *env,
    jobject /* this */,
    jboolean enabled) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    gEngine->getSynthCore().setDrumRoundRobinEnabled(enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeSetChannelRoundRobinEnabled(
    JNIEnv *env,
    jobject /* this */,
    jint channel,
    jboolean enabled) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    gEngine->getSynthCore().setChannelRoundRobinEnabled(channel, enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeSetChannelDrumMode(
    JNIEnv *env,
    jobject /* this */,
    jint channel,
    jboolean isDrum) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    gEngine->getSynthCore().setChannelDrumMode(channel, isDrum == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeResetDrumRoundRobin(
    JNIEnv *env,
    jobject /* this */) {
    if (gEngine) {
        gEngine->getSynthCore().resetDrumRoundRobin();
    }
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeSetChannelSynthParams(
    JNIEnv *env,
    jobject /* this */,
    jint channel,
    jboolean customEnabled,
    jfloat attackSec,
    jfloat holdSec,
    jfloat decaySec,
    jfloat sustainLevel,
    jfloat releaseSec,
    jfloat cutoffHz,
    jfloat resonance,
    jint filterType,
    jfloat velToFilter,
    jfloat filterEnvAmount,
    jfloat vibratoDepthCents,
    jfloat vibratoRateHz,
    jfloat vibratoDelaySec,
    jint coarseTuneSemis,
    jint fineTuneCents,
    jfloat velSensitivity,
    jfloat stereoWidth,
    jfloat driveGain) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    gEngine->getSynthCore().setChannelSynthParams(
        channel,
        customEnabled == JNI_TRUE,
        attackSec,
        holdSec,
        decaySec,
        sustainLevel,
        releaseSec,
        cutoffHz,
        resonance,
        filterType,
        velToFilter,
        filterEnvAmount,
        vibratoDepthCents,
        vibratoRateHz,
        vibratoDelaySec,
        coarseTuneSemis,
        fineTuneCents,
        velSensitivity,
        stereoWidth,
        driveGain
    );
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeResetChannelSynthParams(
    JNIEnv *env,
    jobject /* this */,
    jint channel) {
    if (gEngine) {
        gEngine->getSynthCore().resetChannelSynthParams(channel);
    }
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeSetMasterReverbParams(
    JNIEnv *env,
    jobject /* this */,
    jfloat roomSize,
    jfloat damping,
    jfloat wetScale) {
    if (gEngine) {
        gEngine->getSynthCore().setMasterReverbParams(roomSize, damping, wetScale);
    }
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeSetMasterChorusParams(
    JNIEnv *env,
    jobject /* this */,
    jfloat rateHz,
    jfloat depthMs,
    jfloat feedback,
    jfloat wetScale) {
    if (gEngine) {
        gEngine->getSynthCore().setMasterChorusParams(rateHz, depthMs, feedback, wetScale);
    }
}

JNIEXPORT jboolean JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeRegisterSampleFromFile(
    JNIEnv *env,
    jobject /* this */,
    jint sampleId,
    jstring filePath,
    jlong byteOffset,
    jint lengthSamples,
    jint stereoType,
    jint sampleRate,
    jint rootKey,
    jint tuningCents,
    jint loopStart,
    jint loopEnd,
    jboolean isLooped) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    if (filePath == nullptr || lengthSamples <= 0) return JNI_FALSE;
    if (gEngine->getSynthCore().hasSample(sampleId)) {
        return JNI_TRUE;
    }
    const char *cPath = env->GetStringUTFChars(filePath, nullptr);
    if (!cPath) return JNI_FALSE;
    bool ok = gEngine->getSynthCore().registerSampleFromFile(
        sampleId, cPath, static_cast<int64_t>(byteOffset), lengthSamples,
        stereoType, sampleRate, rootKey, tuningCents,
        loopStart, loopEnd, isLooped == JNI_TRUE);
    env->ReleaseStringUTFChars(filePath, cPath);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeLoadNordFileToChannel(
    JNIEnv *env,
    jobject /* this */,
    jint channel,
    jstring filePath) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    if (filePath == nullptr) return JNI_FALSE;
    const char *cPath = env->GetStringUTFChars(filePath, nullptr);
    if (!cPath) return JNI_FALSE;
    bool ok = gEngine->getSynthCore().loadNordFileToChannel(channel, cPath);
    env->ReleaseStringUTFChars(filePath, cPath);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeLoadNordPiano(
    JNIEnv *env,
    jobject /* this */,
    jint slot,
    jstring filePath) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    if (filePath == nullptr) return JNI_FALSE;
    const char *cPath = env->GetStringUTFChars(filePath, nullptr);
    if (!cPath) return JNI_FALSE;
    bool ok = gEngine->getSynthCore().loadNordPiano(slot, cPath);
    env->ReleaseStringUTFChars(filePath, cPath);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeLoadNordSample(
    JNIEnv *env,
    jobject /* this */,
    jint layer,
    jstring filePath) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    if (filePath == nullptr) return JNI_FALSE;
    const char *cPath = env->GetStringUTFChars(filePath, nullptr);
    if (!cPath) return JNI_FALSE;
    bool ok = gEngine->getSynthCore().loadNordSample(layer, cPath);
    env->ReleaseStringUTFChars(filePath, cPath);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeLoadNordProgram(
    JNIEnv *env,
    jobject /* this */,
    jstring filePath,
    jstring soundFoldersPath) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    if (filePath == nullptr) return JNI_FALSE;
    const char *cPath = env->GetStringUTFChars(filePath, nullptr);
    const char *cFolders = (soundFoldersPath != nullptr) ? env->GetStringUTFChars(soundFoldersPath, nullptr) : nullptr;
    bool ok = false;
    if (cPath) {
        ok = gEngine->getSynthCore().loadNordProgram(cPath, cFolders ? cFolders : "");
    }
    if (cPath) env->ReleaseStringUTFChars(filePath, cPath);
    if (cFolders) env->ReleaseStringUTFChars(soundFoldersPath, cFolders);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeSetNordParam(
    JNIEnv *env,
    jobject /* this */,
    jstring paramId,
    jfloat value) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    if (paramId == nullptr) return;
    const char *cId = env->GetStringUTFChars(paramId, nullptr);
    if (cId) {
        gEngine->getSynthCore().setNordParam(cId, value);
        env->ReleaseStringUTFChars(paramId, cId);
    }
}

JNIEXPORT jfloat JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeGetNordParam(
    JNIEnv *env,
    jobject /* this */,
    jstring paramId) {
    if (!gEngine || paramId == nullptr) return 0.0f;
    const char *cId = env->GetStringUTFChars(paramId, nullptr);
    float val = 0.0f;
    if (cId) {
        val = gEngine->getSynthCore().getNordParam(cId);
        env->ReleaseStringUTFChars(paramId, cId);
    }
    return val;
}

JNIEXPORT jstring JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeInspectNordFile(
    JNIEnv *env,
    jobject /* this */,
    jstring filePath) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    if (filePath == nullptr) {
        return env->NewStringUTF("{\"valid\":false,\"error\":\"Path nulo\"}");
    }
    const char *cPath = env->GetStringUTFChars(filePath, nullptr);
    std::string json = "{\"valid\":false}";
    if (cPath) {
        json = gEngine->getSynthCore().inspectNordFile(cPath);
        env->ReleaseStringUTFChars(filePath, cPath);
    }
    return env->NewStringUTF(json.c_str());
}

JNIEXPORT jboolean JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeSaveNordProgram(
    JNIEnv *env,
    jobject /* this */,
    jstring filePath,
    jstring programName,
    jstring categoryName) {
    if (!gEngine) {
        gEngine = std::make_unique<arranger::OboeAudioEngine>();
    }
    if (filePath == nullptr) return JNI_FALSE;
    const char *cPath = env->GetStringUTFChars(filePath, nullptr);
    const char *cName = (programName != nullptr) ? env->GetStringUTFChars(programName, nullptr) : nullptr;
    const char *cCat  = (categoryName != nullptr) ? env->GetStringUTFChars(categoryName, nullptr) : nullptr;
    bool ok = false;
    if (cPath) {
        ok = gEngine->getSynthCore().saveNordProgram(cPath, cName ? cName : "Custom Stage 4", cCat ? cCat : "Grand");
    }
    if (cPath) env->ReleaseStringUTFChars(filePath, cPath);
    if (cName) env->ReleaseStringUTFChars(programName, cName);
    if (cCat)  env->ReleaseStringUTFChars(categoryName, cCat);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeGetActiveVoices(
    JNIEnv *env,
    jobject /* this */) {
    if (gEngine) {
        return gEngine->getSynthCore().getActiveVoiceCount();
    }
    return 0;
}

JNIEXPORT jboolean JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeIsRunning(
    JNIEnv *env,
    jobject /* this */) {
    if (gEngine) {
        return gEngine->isRunning() ? JNI_TRUE : JNI_FALSE;
    }
    return JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeIsExclusiveMode(
    JNIEnv *env,
    jobject /* this */) {
    if (gEngine) {
        return gEngine->isExclusiveMode() ? JNI_TRUE : JNI_FALSE;
    }
    return JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeGetXRunCount(
    JNIEnv *env,
    jobject /* this */) {
    if (gEngine) {
        return gEngine->getXRunCount();
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeGetDroppedCommands(
    JNIEnv *env,
    jobject /* this */) {
    if (gEngine) {
        return static_cast<jlong>(gEngine->getSynthCore().getDroppedCommandCount());
    }
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeTransposeStyleNote(
    JNIEnv *env,
    jobject /* this */,
    jint srcMidiNote,
    jint srcChannel,
    jint dstChannel,
    jint srcRoot,
    jint srcChord,
    jint ntr,
    jint ntt,
    jboolean bassOn,
    jint highKey,
    jint noteLow,
    jint noteHigh,
    jint rtr,
    jint playedRoot,
    jint playedChord,
    jint bassPedalRoot) {
    arranger::CtabRule rule;
    rule.srcChannel = static_cast<uint8_t>(srcChannel & 0x0F);
    rule.dstChannel = static_cast<uint8_t>(dstChannel & 0x0F);
    rule.srcRoot = static_cast<uint8_t>(srcRoot % 12);
    rule.srcChord = static_cast<uint8_t>(srcChord & 0xFF);
    rule.ntr = static_cast<uint8_t>(ntr & 0xFF);
    rule.ntt = static_cast<uint8_t>(ntt & 0x7F);
    rule.bassOn = (bassOn == JNI_TRUE);
    rule.highKey = static_cast<uint8_t>(highKey & 0x7F);
    rule.noteLow = static_cast<uint8_t>(noteLow & 0x7F);
    rule.noteHigh = static_cast<uint8_t>(noteHigh & 0x7F);
    rule.rtr = static_cast<uint8_t>(rtr & 0xFF);

    return arranger::YamahaArrangerEngine::transposeStyleNote(
        srcMidiNote,
        rule,
        playedRoot,
        static_cast<uint8_t>(playedChord & 0xFF),
        bassPedalRoot
    );
}

JNIEXPORT jint JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeRemapXgDrumToGm(
    JNIEnv *env,
    jobject /* this */,
    jint note) {
    return static_cast<jint>(arranger::YamahaArrangerEngine::remapXgDrumToGm(static_cast<uint8_t>(note & 0x7F)));
}

JNIEXPORT jintArray JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeGenerateRightHandHarmony(
    JNIEnv *env,
    jobject /* this */,
    jint melodyNote,
    jint playedRoot,
    jint playedChord,
    jboolean enableCloseHarmony,
    jboolean enableWideHarmony,
    jboolean enableThirdHarmony) {
    std::vector<int> notes = arranger::YamahaArrangerEngine::generateRightHandHarmony(
        melodyNote,
        playedRoot,
        static_cast<uint8_t>(playedChord & 0xFF),
        enableCloseHarmony == JNI_TRUE,
        enableWideHarmony == JNI_TRUE,
        enableThirdHarmony == JNI_TRUE
    );
    jintArray result = env->NewIntArray(static_cast<jsize>(notes.size()));
    if (result != nullptr && !notes.empty()) {
        env->SetIntArrayRegion(result, 0, static_cast<jsize>(notes.size()), notes.data());
    }
    return result;
}

JNIEXPORT jint JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeComputeFillInJumpTick(
    JNIEnv * /* env */,
    jobject /* this */,
    jint currentSectionTick,
    jint ticksPerMeasure,
    jint fillInTotalTicks) {
    return static_cast<jint>(arranger::ArrangerRealtimeController::computeFillInJumpTick(
        static_cast<int>(currentSectionTick),
        static_cast<int>(ticksPerMeasure),
        static_cast<int>(fillInTotalTicks)
    ));
}

static uint32_t gVelocityRngState = 0x12345678u;

JNIEXPORT jint JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeScaleVariationVelocity(
    JNIEnv * /* env */,
    jobject /* this */,
    jint rawVel,
    jint variationIndex0to3) {
    return static_cast<jint>(arranger::ArrangerRealtimeController::scaleVariationVelocity(
        static_cast<uint8_t>(std::clamp(static_cast<int>(rawVel), 1, 127)),
        static_cast<int>(variationIndex0to3),
        gVelocityRngState
    ));
}

JNIEXPORT jint JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeTransposeMultiEngineNote(
    JNIEnv * /* env */,
    jobject /* this */,
    jint engineType,
    jint srcMidiNote,
    jint srcChannel,
    jint dstChannel,
    jint srcRoot,
    jint srcChord,
    jint ntr,
    jint ntt,
    jboolean bassOn,
    jint highKey,
    jint noteLow,
    jint noteHigh,
    jint playedRoot,
    jint playedChord,
    jint bassPedalRoot,
    jint korgWrapAroundKey,
    jboolean bassToLowest,
    jint nttMode,
    jboolean closeVoicingEnabled,
    jboolean octaveBassEnabled,
    jboolean fullCv6Enabled) {
    switch (engineType) {
        case 2: // KORG PA-SERIES (STI / STY / CV1..CV6 / Parallel NTT / True Close Voicing)
            return MultiArranger::KorgArrangerEngine::transposeNote(
                srcMidiNote, srcChannel, dstChannel,
                srcRoot, srcChord, ntr, ntt, bassOn == JNI_TRUE,
                highKey, noteLow, noteHigh,
                playedRoot, playedChord, bassPedalRoot,
                korgWrapAroundKey, bassToLowest == JNI_TRUE,
                nttMode, closeVoicingEnabled == JNI_TRUE,
                octaveBassEnabled == JNI_TRUE,
                fullCv6Enabled == JNI_TRUE
            );
        case 3: // KETRON SD / AUDYA (KPAT / NTT12 38-Chord / Riff=2 vs Chord=1 / Live Guitar)
            return MultiArranger::KetronArrangerEngine::transposeNote(
                srcMidiNote, srcChannel, dstChannel,
                srcRoot, srcChord, ntr, ntt, bassOn == JNI_TRUE,
                highKey, noteLow, noteHigh,
                playedRoot, playedChord, bassPedalRoot,
                bassToLowest == JNI_TRUE,
                nttMode == 2
            );
        case 4: // ROLAND G8 / EV / STL (MAJ/MIN/7TH / Adaptive C4-Centered Voicing)
            return MultiArranger::RolandArrangerEngine::transposeNote(
                srcMidiNote, srcChannel, dstChannel,
                srcRoot, srcChord, ntr, ntt, bassOn == JNI_TRUE,
                highKey, noteLow, noteHigh,
                playedRoot, playedChord, bassPedalRoot,
                bassToLowest == JNI_TRUE,
                closeVoicingEnabled == JNI_TRUE
            );
        default: { // YAMAHA SFF1/SFF2 fallback (1)
            arranger::CtabRule rule;
            rule.srcChannel = static_cast<uint8_t>(srcChannel & 0x0F);
            rule.dstChannel = static_cast<uint8_t>(dstChannel & 0x0F);
            rule.srcRoot = static_cast<uint8_t>(srcRoot % 12);
            rule.srcChord = static_cast<uint8_t>(srcChord & 0xFF);
            rule.ntr = static_cast<uint8_t>(ntr & 0xFF);
            rule.ntt = static_cast<uint8_t>(ntt & 0x7F);
            rule.bassOn = (bassOn == JNI_TRUE);
            rule.highKey = static_cast<uint8_t>(highKey & 0x7F);
            rule.noteLow = static_cast<uint8_t>(noteLow & 0x7F);
            rule.noteHigh = static_cast<uint8_t>(noteHigh & 0x7F);
            rule.rtr = 0;
            return arranger::YamahaArrangerEngine::transposeStyleNote(
                srcMidiNote, rule, playedRoot, static_cast<uint8_t>(playedChord & 0xFF), bassPedalRoot
            );
        }
    }
}

JNIEXPORT jint JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeClassifyChordVariation(
    JNIEnv * /* env */,
    jobject /* this */,
    jint playedChordId,
    jboolean enableFullCv6) {
    return static_cast<jint>(MultiArranger::classifyKorgCv6(playedChordId, enableFullCv6 == JNI_TRUE));
}

JNIEXPORT jint JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeQuantizeTick1920(
    JNIEnv * /* env */,
    jobject /* this */,
    jint rawTick,
    jint gridTicks,
    jint totalTicks) {
    return static_cast<jint>(MultiArranger::RtosSequencerMath::quantizeTick1920(
        static_cast<int32_t>(rawTick),
        static_cast<int32_t>(gridTicks),
        static_cast<int32_t>(totalTicks)
    ));
}

JNIEXPORT jint JNICALL
Java_com_example_domain_audio_NativeAudioBridge_nativeComputeRecordedDurationTicks(
    JNIEnv * /* env */,
    jobject /* this */,
    jint rawOnTick,
    jint rawOffTick,
    jint originalLoopTick,
    jint currentLoopTick,
    jint totalTicks,
    jlong timestampOnNs,
    jlong timestampOffNs,
    jfloat bpm,
    jboolean isDrumTrack) {
    return static_cast<jint>(MultiArranger::RtosSequencerMath::computeRecordedDurationTicks(
        static_cast<int32_t>(rawOnTick),
        static_cast<int32_t>(rawOffTick),
        static_cast<int32_t>(originalLoopTick),
        static_cast<int32_t>(currentLoopTick),
        static_cast<int32_t>(totalTicks),
        static_cast<int64_t>(timestampOnNs),
        static_cast<int64_t>(timestampOffNs),
        static_cast<float>(bpm),
        isDrumTrack == JNI_TRUE
    ));
}

} // extern "C"



