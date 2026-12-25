// FireEmu native core — JNI bridge to the system-emulation engine.
//
// Default build (FIREEMU_WITH_QEMU undefined): this file compiles an
// *interface stub*. It implements every JNI entry point declared by
// com.fireemu.core.emu.NativeCore with honest "not linked" answers, so the
// Android app can probe the library, explain what is missing, and show
// build instructions instead of pretending to run a guest.
//
// Linked build (see native/README.md and native/build-qemu.sh):
//   -DFIREEMU_WITH_QEMU=ON -DQEMU_BUILD_DIR=<qemu build output>
// compiles the same entry points on top of a QEMU arm-softmmu build
// cross-compiled for Android (Limbo-style, TCG — no root, no KVM needed).
// In that build nativeVersion() reports the QEMU version and
// nativeSupportedMachines() advertises the machine models that are
// actually compiled in (expected: goldfish / ranchu style emulator
// machines). Retail-device images (Flame, Nexus 4, ...) additionally need
// an exact hardware machine model; FireEmu's compatibility checker already
// refuses to call those bootable.

#include <jni.h>
#include <string>

#ifdef FIREEMU_WITH_QEMU
#include "fireemu_qemu.h"
#endif

namespace {

std::string VersionString() {
#ifdef FIREEMU_WITH_QEMU
    return fireemu_qemu_version();
#else
    return "fireemu-core 0.0.0.1-stub (QEMU not linked)";
#endif
}

jstring ToJavaString(JNIEnv* env, const std::string& value) {
    return env->NewStringUTF(value.c_str());
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_fireemu_core_emu_NativeCore_nativeVersion(JNIEnv* env, jobject /*thiz*/) {
    return ToJavaString(env, VersionString());
}

JNIEXPORT jobjectArray JNICALL
Java_com_fireemu_core_emu_NativeCore_nativeSupportedMachines(JNIEnv* env, jobject /*thiz*/) {
#ifdef FIREEMU_WITH_QEMU
    const char* const* machines = fireemu_qemu_supported_machines();
    int count = 0;
    while (machines[count] != nullptr) count++;
    jobjectArray result =
        env->NewObjectArray(count, env->FindClass("java/lang/String"), nullptr);
    for (int i = 0; i < count; ++i) {
        env->SetObjectArrayElement(result, i, ToJavaString(env, machines[i]));
    }
    return result;
#else
    (void)env;
    return env->NewObjectArray(0, env->FindClass("java/lang/String"), nullptr);
#endif
}

JNIEXPORT jboolean JNICALL
Java_com_fireemu_core_emu_NativeCore_nativeSupportsSaveStates(JNIEnv* /*env*/, jobject /*thiz*/) {
#ifdef FIREEMU_WITH_QEMU
    return fireemu_qemu_supports_save_states() ? JNI_TRUE : JNI_FALSE;
#else
    return JNI_FALSE;
#endif
}

JNIEXPORT jboolean JNICALL
Java_com_fireemu_core_emu_NativeCore_nativeSupportsSnapshots(JNIEnv* /*env*/, jobject /*thiz*/) {
#ifdef FIREEMU_WITH_QEMU
    return fireemu_qemu_supports_snapshots() ? JNI_TRUE : JNI_FALSE;
#else
    return JNI_FALSE;
#endif
}

JNIEXPORT jstring JNICALL
Java_com_fireemu_core_emu_NativeCore_nativeStart(
    JNIEnv* env, jobject /*thiz*/,
    jobjectArray firmwarePaths, jstring sdcardPath, jstring userdataPath,
    jstring machine, jint width, jint height, jint ramMb, jint cpuCores) {
#ifdef FIREEMU_WITH_QEMU
    std::string firmwareCsv;
    jsize count = env->GetArrayLength(firmwarePaths);
    for (jsize i = 0; i < count; ++i) {
        auto entry = reinterpret_cast<jstring>(env->GetObjectArrayElement(firmwarePaths, i));
        const char* chars = env->GetStringUTFChars(entry, nullptr);
        if (!firmwareCsv.empty()) firmwareCsv += ";";
        firmwareCsv += chars ? chars : "";
        if (chars) env->ReleaseStringUTFChars(entry, chars);
    }
    auto toStdString = [env](jstring value) {
        const char* chars = env->GetStringUTFChars(value, nullptr);
        std::string result = chars ? chars : "";
        if (chars) env->ReleaseStringUTFChars(value, chars);
        return result;
    };
    std::string log = fireemu_qemu_start(
        firmwareCsv.c_str(),
        toStdString(sdcardPath).c_str(),
        toStdString(userdataPath).c_str(),
        toStdString(machine).c_str(),
        width, height, ramMb, cpuCores);
    return ToJavaString(env, log);
#else
    (void)firmwarePaths; (void)sdcardPath; (void)userdataPath;
    (void)machine; (void)width; (void)height; (void)ramMb; (void)cpuCores;
    return ToJavaString(env,
        "ERROR:QEMU system-emulation core is not linked into this FireEmu build; "
        "the guest was NOT started. Build the core as described in native/README.md "
        "(native/build-qemu.sh) and rebuild with -DFIREEMU_WITH_QEMU=ON. "
        "FireEmu will not simulate a boot screen in its place.");
#endif
}

JNIEXPORT jboolean JNICALL
Java_com_fireemu_core_emu_NativeCore_nativePause(JNIEnv* /*env*/, jobject /*thiz*/) {
#ifdef FIREEMU_WITH_QEMU
    return fireemu_qemu_pause() ? JNI_TRUE : JNI_FALSE;
#else
    return JNI_FALSE;
#endif
}

JNIEXPORT jboolean JNICALL
Java_com_fireemu_core_emu_NativeCore_nativeResume(JNIEnv* /*env*/, jobject /*thiz*/) {
#ifdef FIREEMU_WITH_QEMU
    return fireemu_qemu_resume() ? JNI_TRUE : JNI_FALSE;
#else
    return JNI_FALSE;
#endif
}

JNIEXPORT jboolean JNICALL
Java_com_fireemu_core_emu_NativeCore_nativeStop(JNIEnv* /*env*/, jobject /*thiz*/) {
#ifdef FIREEMU_WITH_QEMU
    return fireemu_qemu_stop() ? JNI_TRUE : JNI_FALSE;
#else
    return JNI_FALSE;
#endif
}

JNIEXPORT jboolean JNICALL
Java_com_fireemu_core_emu_NativeCore_nativeSnapshot(
    JNIEnv* env, jobject /*thiz*/, jstring outputPath) {
#ifdef FIREEMU_WITH_QEMU
    const char* chars = env->GetStringUTFChars(outputPath, nullptr);
    bool ok = chars && fireemu_qemu_snapshot(chars);
    if (chars) env->ReleaseStringUTFChars(outputPath, chars);
    return ok ? JNI_TRUE : JNI_FALSE;
#else
    (void)env; (void)outputPath;
    return JNI_FALSE;
#endif
}

JNIEXPORT jboolean JNICALL
Java_com_fireemu_core_emu_NativeCore_nativeSaveState(
    JNIEnv* env, jobject /*thiz*/, jstring outputPath) {
#ifdef FIREEMU_WITH_QEMU
    const char* chars = env->GetStringUTFChars(outputPath, nullptr);
    bool ok = chars && fireemu_qemu_save_state(chars);
    if (chars) env->ReleaseStringUTFChars(outputPath, chars);
    return ok ? JNI_TRUE : JNI_FALSE;
#else
    (void)env; (void)outputPath;
    return JNI_FALSE;
#endif
}

JNIEXPORT jboolean JNICALL
Java_com_fireemu_core_emu_NativeCore_nativeRestoreState(
    JNIEnv* env, jobject /*thiz*/, jstring inputPath) {
#ifdef FIREEMU_WITH_QEMU
    const char* chars = env->GetStringUTFChars(inputPath, nullptr);
    bool ok = chars && fireemu_qemu_restore_state(chars);
    if (chars) env->ReleaseStringUTFChars(inputPath, chars);
    return ok ? JNI_TRUE : JNI_FALSE;
#else
    (void)env; (void)inputPath;
    return JNI_FALSE;
#endif
}

JNIEXPORT jdouble JNICALL
Java_com_fireemu_core_emu_NativeCore_nativeGetFps(JNIEnv* /*env*/, jobject /*thiz*/) {
#ifdef FIREEMU_WITH_QEMU
    return fireemu_qemu_get_fps();
#else
    return -1.0;  // Unknown: no real frames are being produced.
#endif
}

}  // extern "C"
