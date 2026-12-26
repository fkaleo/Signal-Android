// SPDX-License-Identifier: AGPL-3.0-only
#include <jni.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "tinyasr.h"

#define JNI(name) Java_org_thoughtcrime_securesms_audio_transcription_TinyAsr_##name
#define DATA(buffer) (*env)->GetDirectBufferAddress(env, buffer)
#define SIZE(buffer) (*env)->GetDirectBufferCapacity(env, buffer)

typedef struct detector detector;
extern detector *signal_detector_new(const uint8_t *, size_t, const uint8_t *, size_t);
extern const char *signal_detector_push(detector *, const float *, size_t, bool);
extern void signal_detector_free(detector *);
extern const char *signal_file_push(tinyasr_file *, const float *, size_t, bool);

typedef struct {
  detector *lid;
  tinyasr_models *models;
  tinyasr_file *file;
} stream;

static void release(stream *s) {
  if (!s) return;
  signal_detector_free(s->lid);
  tinyasr_file_free(s->file);
  tinyasr_free(s->models);
  free(s);
}

JNIEXPORT jlong JNICALL JNI(create)(JNIEnv *env, jobject self, jobject model, jobject vad, jstring language) {
  if (SIZE(model) <= 0 || SIZE(vad) <= 0) return 0;
  stream *s = calloc(1, sizeof(*s));
  if (!s) return 0;
  if (!language) {
    s->lid = signal_detector_new(DATA(model), SIZE(model), DATA(vad), SIZE(vad));
  } else {
    s->models = tinyasr_load(DATA(model), SIZE(model), DATA(vad), SIZE(vad), NULL, 0);
    if (s->models) {
      tinyasr_set_threads(s->models, 2);
      const char *code = (*env)->GetStringUTFChars(env, language, NULL);
      if (code) {
        s->file = tinyasr_file_new(s->models, NULL, 0, code, 0);
        (*env)->ReleaseStringUTFChars(env, language, code);
      }
    }
  }
  if (s->lid || s->file) return (jlong)(intptr_t)s;
  release(s);
  return 0;
}

// A null buffer is the only end-of-input marker. Kotlin closes the handle
// synchronously on this same thread, including after cancellation or error.
JNIEXPORT jbyteArray JNICALL JNI(feed)(JNIEnv *env, jobject self, jlong handle, jobject pcm, jint count) {
  stream *s = (stream *)(intptr_t)handle;
  if (!s || count < 0 || count > 16000 || (pcm ? SIZE(pcm) < count * 4 : count != 0)) return NULL;
  const float *input = pcm ? DATA(pcm) : NULL;
  if (pcm && !input) return NULL;
  const char *out = s->lid ? signal_detector_push(s->lid, input, count, !pcm)
                           : signal_file_push(s->file, input, count, !pcm);
  if (!out) return NULL;
  size_t length = strlen(out);
  if (length > INT32_MAX) return NULL;
  jbyteArray bytes = (*env)->NewByteArray(env, (jsize)length);
  if (bytes && length) (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)length, (const jbyte *)out);
  return bytes;
}

JNIEXPORT void JNICALL JNI(destroy)(JNIEnv *env, jobject self, jlong handle) {
  release((stream *)(intptr_t)handle);
}
