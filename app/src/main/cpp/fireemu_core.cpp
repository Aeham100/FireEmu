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
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <vector>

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

#ifdef FIREEMU_WITH_QEMU

// Latest guest frame, kept as tightly packed rows so Kotlin can hand the
// bytes straight to a Bitmap. The adapter invokes the callback with the
// big QEMU lock held, so this copies pixels and returns: no JNI calls, no
// allocation-heavy work beyond the (amortised) vector resize.
struct FrameStore {
    std::mutex mutex;
    std::vector<uint8_t> pixels;
    int width = 0;
    int height = 0;
    int bytesPerPixel = 0;
    uint64_t sequence = 0;
};

FrameStore& GetFrameStore() {
    static FrameStore store;
    return store;
}

void OnGuestFrame(void* /*ctx*/, const uint8_t* pixels, int width, int height,
                  int stride, int bpp) {
    const int bytesPerPixel = (bpp + 7) / 8;
    if (pixels == nullptr || width <= 0 || height <= 0 || bytesPerPixel <= 0) {
        return;
    }
    if (stride < width * bytesPerPixel) {
        return;  // malformed frame geometry; ignore rather than copy garbage
    }
    FrameStore& store = GetFrameStore();
    std::lock_guard<std::mutex> lock(store.mutex);
    const size_t rowBytes = static_cast<size_t>(width) * bytesPerPixel;
    store.pixels.resize(rowBytes * static_cast<size_t>(height));
    for (int y = 0; y < height; ++y) {
        std::memcpy(store.pixels.data() + static_cast<size_t>(y) * rowBytes,
                    pixels + static_cast<size_t>(y) * stride, rowBytes);
    }
    store.width = width;
    store.height = height;
    store.bytesPerPixel = bytesPerPixel;
    ++store.sequence;
}

std::once_flag g_frame_registration;

void EnsureFrameCallbackRegistered() {
    std::call_once(g_frame_registration, [] {
        fireemu_qemu_set_frame_callback(&OnGuestFrame, nullptr);
    });
}

bool CopyLatestFrame(std::vector<uint8_t>* pixels, int* width, int* height,
                     int* bytesPerPixel, uint64_t* sequence) {
    FrameStore& store = GetFrameStore();
    std::lock_guard<std::mutex> lock(store.mutex);
    if (store.pixels.empty() || store.width <= 0 || store.height <= 0) {
        return false;
    }
    *pixels = store.pixels;
    *width = store.width;
    *height = store.height;
    *bytesPerPixel = store.bytesPerPixel;
    *sequence = store.sequence;
    return true;
}

#endif  // FIREEMU_WITH_QEMU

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
    EnsureFrameCallbackRegistered();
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

/*
 * QEMU data directory (firmware/option-ROM files such as efi-virtio.rom).
 * The adapter reads FIREEMU_QEMU_DATA_DIR when a guest starts and passes
 * it to QEMU as -L. Without it, device realise can call exit(1) inside
 * QEMU when a ROM file is missing — on Android that would kill the
 * hosting app process, so the app extracts the bundled ROMs to its
 * private files directory and calls this before starting a guest.
 */
JNIEXPORT void JNICALL
Java_com_fireemu_core_emu_NativeCore_nativeSetQemuDataDir(JNIEnv* env, jobject /*thiz*/,
                                                          jstring path) {
#ifdef FIREEMU_WITH_QEMU
    const char* chars = env->GetStringUTFChars(path, nullptr);
    if (chars != nullptr) {
        setenv("FIREEMU_QEMU_DATA_DIR", chars, 1);
        env->ReleaseStringUTFChars(path, chars);
    }
#else
    (void)env;
    (void)path;
#endif
}

/* Pointer input in QEMU absolute coordinates (0..0x7FFF per axis). */
JNIEXPORT jboolean JNICALL
Java_com_fireemu_core_emu_NativeCore_nativeSendPointer(JNIEnv* /*env*/, jobject /*thiz*/,
                                                       jint xAbs, jint yAbs, jboolean down) {
#ifdef FIREEMU_WITH_QEMU
    return fireemu_qemu_send_pointer(xAbs, yAbs, down == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
#else
    (void)xAbs; (void)yAbs; (void)down;
    return JNI_FALSE;
#endif
}

/* Keyboard input; qKeyCode is a QEMU QKeyCode enum value. */
JNIEXPORT jboolean JNICALL
Java_com_fireemu_core_emu_NativeCore_nativeSendKey(JNIEnv* /*env*/, jobject /*thiz*/,
                                                   jint qKeyCode, jboolean down) {
#ifdef FIREEMU_WITH_QEMU
    return fireemu_qemu_send_key(qKeyCode, down == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
#else
    (void)qKeyCode; (void)down;
    return JNI_FALSE;
#endif
}

/*
 * Latest guest frame as tightly packed pixel rows (row stride =
 * width * bytesPerPixel). Empty array when no frame has arrived yet.
 * Still images returned here are real guest pixels; nothing is drawn
 * by FireEmu itself.
 */
JNIEXPORT jbyteArray JNICALL
Java_com_fireemu_core_emu_NativeCore_nativeCopyFramePixels(JNIEnv* env, jobject /*thiz*/) {
#ifdef FIREEMU_WITH_QEMU
    std::vector<uint8_t> pixels;
    int width = 0, height = 0, bytesPerPixel = 0;
    uint64_t sequence = 0;
    if (!CopyLatestFrame(&pixels, &width, &height, &bytesPerPixel, &sequence)) {
        return env->NewByteArray(0);
    }
    jbyteArray result = env->NewByteArray(static_cast<jsize>(pixels.size()));
    if (result != nullptr && !pixels.empty()) {
        env->SetByteArrayRegion(
            result, 0, static_cast<jsize>(pixels.size()),
            reinterpret_cast<const jbyte*>(pixels.data()));
    }
    return result;
#else
    (void)env;
    return env->NewByteArray(0);
#endif
}

/*
 * Frame geometry of the pixels returned by nativeCopyFramePixels:
 * [width, height, bytesPerPixel, sequenceLo32, sequenceHi32].
 * All zeros when no frame has arrived yet. The sequence counter lets
 * callers detect unchanged frames and skip redundant Bitmap copies.
 */
JNIEXPORT jintArray JNICALL
Java_com_fireemu_core_emu_NativeCore_nativeFrameInfo(JNIEnv* env, jobject /*thiz*/) {
    jint info[5] = {0, 0, 0, 0, 0};
#ifdef FIREEMU_WITH_QEMU
    std::vector<uint8_t> pixels;
    int width = 0, height = 0, bytesPerPixel = 0;
    uint64_t sequence = 0;
    if (CopyLatestFrame(&pixels, &width, &height, &bytesPerPixel, &sequence)) {
        info[0] = width;
        info[1] = height;
        info[2] = bytesPerPixel;
        info[3] = static_cast<jint>(sequence & 0xFFFFFFFFu);
        info[4] = static_cast<jint>((sequence >> 32) & 0xFFFFFFFFu);
    }
#endif
    jintArray result = env->NewIntArray(5);
    if (result != nullptr) {
        env->SetIntArrayRegion(result, 0, 5, info);
    }
    return result;
}

}  // extern "C"
