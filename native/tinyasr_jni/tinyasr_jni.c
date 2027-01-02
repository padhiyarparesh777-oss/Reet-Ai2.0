/*
 * Minimal C JNI bridge for dkaraush/tinyasr (Apache 2.0).
 * Target Kotlin class: ai.antigem.data.audio.tinyasr.TinyAsrNative
 *
 * Build (arm64-v8a):
 *   aarch64-linux-android24-clang -shared -fPIC -O3 -Wl,-z,max-page-size=16384 \
 *     -I<tinyasr>/include tinyasr_jni.c <tinyasr>/target/aarch64-linux-android/release/libtinyasr.a \
 *     -llog -lm -ldl -o app/src/main/jniLibs/arm64-v8a/libtinyasr_jni.so
 */

#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "tinyasr.h"

static void throw_runtime(JNIEnv *env, const char *msg) {
    jclass ex = (*env)->FindClass(env, "java/lang/RuntimeException");
    if (ex != NULL) {
        (*env)->ThrowNew(env, ex, (msg != NULL && msg[0] != '\0') ? msg : "TinyASR native error");
    }
}

JNIEXPORT jint JNICALL
Java_ai_antigem_data_audio_tinyasr_TinyAsrNative_nativeVersion(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)tinyasr_version();
}

JNIEXPORT jlong JNICALL
Java_ai_antigem_data_audio_tinyasr_TinyAsrNative_nativeLoadFile(
    JNIEnv *env, jclass clazz, jstring asrPath, jstring vadPath, jint threads
) {
    (void)clazz;
    if (asrPath == NULL || vadPath == NULL) {
        throw_runtime(env, "Model path is null");
        return 0L;
    }
    const char *asr_c = (*env)->GetStringUTFChars(env, asrPath, NULL);
    const char *vad_c = (*env)->GetStringUTFChars(env, vadPath, NULL);
    if (asr_c == NULL || vad_c == NULL) {
        if (asr_c != NULL) (*env)->ReleaseStringUTFChars(env, asrPath, asr_c);
        if (vad_c != NULL) (*env)->ReleaseStringUTFChars(env, vadPath, vad_c);
        throw_runtime(env, "Failed to read model path");
        return 0L;
    }

    char err[512];
    err[0] = '\0';
    tinyasr_models *m = tinyasr_load_file(asr_c, vad_c, err, sizeof(err));

    (*env)->ReleaseStringUTFChars(env, asrPath, asr_c);
    (*env)->ReleaseStringUTFChars(env, vadPath, vad_c);

    if (m == NULL) {
        throw_runtime(env, err[0] != '\0' ? err : "tinyasr_load_file failed");
        return 0L;
    }
    if (threads > 0) {
        tinyasr_set_threads(m, (uint32_t)threads);
    }
    return (jlong)(uintptr_t)m;
}

JNIEXPORT void JNICALL
Java_ai_antigem_data_audio_tinyasr_TinyAsrNative_nativeFreeModels(
    JNIEnv *env, jclass clazz, jlong modelsHandle
) {
    (void)env;
    (void)clazz;
    if (modelsHandle != 0L) {
        tinyasr_free((tinyasr_models *)(uintptr_t)modelsHandle);
    }
}

JNIEXPORT jlong JNICALL
Java_ai_antigem_data_audio_tinyasr_TinyAsrNative_nativeSessionNew(
    JNIEnv *env, jclass clazz, jlong modelsHandle, jstring lang, jint beam, jboolean lowCpu
) {
    (void)clazz;
    if (modelsHandle == 0L || lang == NULL) {
        throw_runtime(env, "Invalid models handle or language");
        return 0L;
    }
    const char *lang_c = (*env)->GetStringUTFChars(env, lang, NULL);
    if (lang_c == NULL) {
        throw_runtime(env, "Failed to read language code");
        return 0L;
    }

    char err[512];
    err[0] = '\0';
    uint32_t beam_val = beam > 0 ? (uint32_t)beam : 0u;
    tinyasr_session *s = tinyasr_session_new(
        (const tinyasr_models *)(uintptr_t)modelsHandle,
        lang_c,
        NULL,
        beam_val,
        lowCpu ? 1 : 0,
        err,
        sizeof(err)
    );

    (*env)->ReleaseStringUTFChars(env, lang, lang_c);

    if (s == NULL) {
        throw_runtime(env, err[0] != '\0' ? err : "tinyasr_session_new failed");
        return 0L;
    }
    return (jlong)(uintptr_t)s;
}

JNIEXPORT jstring JNICALL
Java_ai_antigem_data_audio_tinyasr_TinyAsrNative_nativeSessionPush(
    JNIEnv *env, jclass clazz, jlong sessionHandle, jfloatArray pcm, jint length
) {
    (void)clazz;
    if (sessionHandle == 0L || pcm == NULL || length <= 0) {
        return (*env)->NewStringUTF(env, "[]");
    }
    jsize array_len = (*env)->GetArrayLength(env, pcm);
    if (length > array_len) length = array_len;

    jfloat *samples = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (samples == NULL) {
        return (*env)->NewStringUTF(env, "[]");
    }

    const char *json = tinyasr_session_push(
        (tinyasr_session *)(uintptr_t)sessionHandle,
        (const float *)samples,
        (size_t)length
    );

    (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
    return (*env)->NewStringUTF(env, json != NULL ? json : "[]");
}

JNIEXPORT jstring JNICALL
Java_ai_antigem_data_audio_tinyasr_TinyAsrNative_nativeSessionFinish(
    JNIEnv *env, jclass clazz, jlong sessionHandle
) {
    (void)clazz;
    if (sessionHandle == 0L) {
        return (*env)->NewStringUTF(env, "[]");
    }
    const char *json = tinyasr_session_finish((tinyasr_session *)(uintptr_t)sessionHandle);
    return (*env)->NewStringUTF(env, json != NULL ? json : "[]");
}

JNIEXPORT void JNICALL
Java_ai_antigem_data_audio_tinyasr_TinyAsrNative_nativeSessionFree(
    JNIEnv *env, jclass clazz, jlong sessionHandle
) {
    (void)env;
    (void)clazz;
    if (sessionHandle != 0L) {
        tinyasr_session_free((tinyasr_session *)(uintptr_t)sessionHandle);
    }
}
