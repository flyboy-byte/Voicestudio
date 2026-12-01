// The few calls the app needs from LAME. See Mp3.kt.
#include <jni.h>
#include <stdint.h>
#include "lame.h"

#define FN(name) Java_com_flyboybyte_voicestudio_Mp3_##name

JNIEXPORT jlong JNICALL FN(open)(JNIEnv *env, jobject self, jint rate, jint kbps) {
    lame_t lame = lame_init();
    if (!lame) return 0;
    lame_set_in_samplerate(lame, rate);
    lame_set_out_samplerate(lame, rate);
    lame_set_num_channels(lame, 2);
    lame_set_brate(lame, kbps);
    lame_set_quality(lame, 5);
    // constant bit rate, so there is no header to go back and rewrite
    lame_set_bWriteVbrTag(lame, 0);
    if (lame_init_params(lame) < 0) {
        lame_close(lame);
        return 0;
    }
    return (jlong) (intptr_t) lame;
}

JNIEXPORT jint JNICALL FN(encode)(JNIEnv *env, jobject self, jlong handle, jshortArray pcm, jint frames, jbyteArray out) {
    if (frames < 0 || (*env)->GetArrayLength(env, pcm) < frames * 2) return -1;
    jshort *in = (*env)->GetShortArrayElements(env, pcm, NULL);
    if (!in) return -1;
    jbyte *buffer = (*env)->GetByteArrayElements(env, out, NULL);
    int written = -1;
    if (buffer) {
        written = lame_encode_buffer_interleaved((lame_t) (intptr_t) handle, in, frames,
                                                 (unsigned char *) buffer, (*env)->GetArrayLength(env, out));
        (*env)->ReleaseByteArrayElements(env, out, buffer, 0);
    }
    (*env)->ReleaseShortArrayElements(env, pcm, in, JNI_ABORT);
    return written;
}

JNIEXPORT jint JNICALL FN(flush)(JNIEnv *env, jobject self, jlong handle, jbyteArray out) {
    jbyte *buffer = (*env)->GetByteArrayElements(env, out, NULL);
    if (!buffer) return -1;
    int written = lame_encode_flush((lame_t) (intptr_t) handle, (unsigned char *) buffer, (*env)->GetArrayLength(env, out));
    (*env)->ReleaseByteArrayElements(env, out, buffer, 0);
    return written;
}

JNIEXPORT void JNICALL FN(close)(JNIEnv *env, jobject self, jlong handle) {
    lame_close((lame_t) (intptr_t) handle);
}
