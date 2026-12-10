#include <jni.h>
#include <stdint.h>
#include <string.h>
#include "codec2.h"

#define FAST_MAX_SAMPLES (159 * 320)
#define CLEARER_MAX_SAMPLES 40000

static struct CODEC2 *voice_codec(jint mode) {
    if (mode == 0) return codec2_create(CODEC2_MODE_1200);
    if (mode == 1) return codec2_create(CODEC2_MODE_2400);
    if (mode == 2) return codec2_create(CODEC2_MODE_1600);
    return NULL;
}

JNIEXPORT jbyteArray JNICALL Java_org_goten_app_VoiceCodec_encode(
        JNIEnv *env, jclass type, jshortArray pcm, jint mode) {
    if (pcm == NULL) return NULL;
    int count = (*env)->GetArrayLength(env, pcm);
    if (count < 1600 || count > (mode == 0 ? FAST_MAX_SAMPLES : CLEARER_MAX_SAMPLES)) return NULL;
    struct CODEC2 *codec = voice_codec(mode);
    if (!codec) return NULL;
    int samples = codec2_samples_per_frame(codec);
    int bytes = (codec2_bits_per_frame(codec) + 7) / 8;
    int frames = (count + samples - 1) / samples;
    unsigned char output[1501] = {(unsigned char) mode};
    short frame[320];
    if (samples > 320 || 1 + frames * bytes > sizeof(output)) {
        codec2_destroy(codec);
        return NULL;
    }
    for (int i = 0; i < frames; i++) {
        int left = count - i * samples;
        memset(frame, 0, sizeof(frame));
        (*env)->GetShortArrayRegion(env, pcm, i * samples, left < samples ? left : samples, frame);
        codec2_encode(codec, output + 1 + i * bytes, frame);
    }
    codec2_destroy(codec);
    jbyteArray result = (*env)->NewByteArray(env, 1 + frames * bytes);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, 1 + frames * bytes, (jbyte *) output);
    return result;
}

JNIEXPORT jshortArray JNICALL Java_org_goten_app_VoiceCodec_decode(
        JNIEnv *env, jclass type, jbyteArray encoded) {
    if (encoded == NULL) return NULL;
    int size = (*env)->GetArrayLength(env, encoded);
    if (size < 7 || size > 1501) return NULL;
    unsigned char bytes[1501];
    (*env)->GetByteArrayRegion(env, encoded, 0, size, (jbyte *) bytes);
    struct CODEC2 *codec = voice_codec(bytes[0]);
    if (!codec) return NULL;
    int samples = codec2_samples_per_frame(codec);
    int stride = (codec2_bits_per_frame(codec) + 7) / 8;
    int frames = (size - 1) / stride;
    if ((size - 1) % stride || samples > 320
            || frames * samples > (bytes[0] == 0 ? FAST_MAX_SAMPLES : CLEARER_MAX_SAMPLES)) {
        codec2_destroy(codec);
        return NULL;
    }
    jshortArray result = (*env)->NewShortArray(env, frames * samples);
    if (result) {
        short frame[320];
        for (int i = 0; i < frames; i++) {
            codec2_decode(codec, frame, bytes + 1 + i * stride);
            (*env)->SetShortArrayRegion(env, result, i * samples, samples, frame);
        }
    }
    codec2_destroy(codec);
    return result;
}
