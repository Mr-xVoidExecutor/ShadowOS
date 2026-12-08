#include <jni.h>
#include <string>
#include <memory>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <sys/stat.h>
#include "vmlink_loader.hpp"

#define TAG "Vmers-JNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static ANativeWindow* g_native_window = nullptr;
static std::unique_ptr<vmers::VmContainerLoader> g_container_loader = nullptr;

static std::string fromJava(JNIEnv* env, jstring value) {
    if (!value) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

extern "C" {
JNIEXPORT jboolean JNICALL
Java_com_vmers_app_core_NativeEngine_initVMEnvironment(JNIEnv* env, jobject, jstring rootfs_path, jint, jint, jint) {
    const std::string path = fromJava(env, rootfs_path);
    if (path.empty()) return JNI_FALSE;
    struct stat st{};
    const bool ok = stat(path.c_str(), &st) == 0 && S_ISDIR(st.st_mode);
    LOGI("Rootfs directory preflight: %s (%s)", path.c_str(), ok ? "OK" : "MISSING");
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_vmers_app_core_NativeEngine_getRuntimeDiagnostics(JNIEnv* env, jobject, jstring rootfs_path) {
    vmers::VmConfig config;
    config.rootfs_dir = fromJava(env, rootfs_path);
    vmers::VmContainerLoader loader(config);
    const std::string report = loader.GetRuntimeDiagnostics();
    return env->NewStringUTF(report.c_str());
}

JNIEXPORT jboolean JNICALL
Java_com_vmers_app_core_NativeEngine_startContainerNative(JNIEnv* env, jobject, jstring rootfs_path, jint, jint, jint, jboolean) {
    vmers::VmConfig config;
    config.rootfs_dir = fromJava(env, rootfs_path);
    if (g_container_loader) {
        g_container_loader->StopContainer();
        g_container_loader.reset();
    }
    g_container_loader = std::make_unique<vmers::VmContainerLoader>(config);
    const bool started = g_container_loader->StartContainer();
    LOGE("Guest start refused: %s", g_container_loader->GetRuntimeDiagnostics().c_str());
    return started ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_vmers_app_core_NativeEngine_stopContainerNative(JNIEnv*, jobject) {
    if (g_container_loader) {
        g_container_loader->StopContainer();
        g_container_loader.reset();
    }
}

JNIEXPORT void JNICALL
Java_com_vmers_app_core_NativeEngine_setSurface(JNIEnv* env, jobject, jobject surface) {
    if (g_native_window) {
        ANativeWindow_release(g_native_window);
        g_native_window = nullptr;
    }
    if (surface) {
        g_native_window = ANativeWindow_fromSurface(env, surface);
        LOGI("Host surface attached; no guest compositor is available in this backend.");
    }
}

JNIEXPORT void JNICALL
Java_com_vmers_app_core_NativeEngine_sendTouchEvent(JNIEnv*, jobject, jint, jint, jint, jint) {
    // Input forwarding remains disabled until a guest input service exists.
}

JNIEXPORT jint JNICALL
Java_com_vmers_app_core_NativeEngine_chmodRecursively(JNIEnv* env, jobject, jstring target_path, jint mode) {
    const std::string path = fromJava(env, target_path);
    if (path.empty()) return -1;
    return chmod(path.c_str(), static_cast<mode_t>(mode));
}
} // extern "C"
