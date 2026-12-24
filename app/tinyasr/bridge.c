// SPDX-License-Identifier: AGPL-3.0-only
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "tinyasr.h"
#include "tinylid.h"

#define JNI(name) Java_org_thoughtcrime_securesms_audio_transcription_TinyAsr_##name
#define DATA(buffer) (*env)->GetDirectBufferAddress(env, buffer)
#define SIZE(buffer) (*env)->GetDirectBufferCapacity(env, buffer)

JNIEXPORT jstring JNICALL JNI(detect)(JNIEnv *env, jobject self, jobject lid, jobject vad, jobject pcm) {
  if (SIZE(lid) <= 0 || SIZE(vad) <= 0 || SIZE(pcm) <= 0) return NULL;

  TinylidModel *model = tinylid_load(DATA(lid), SIZE(lid));
  if (!model) return NULL;

  jstring result = NULL;
  size_t count = SIZE(pcm) / sizeof(float);
  float *speech = malloc(count * sizeof(float));
  uint32_t languages = tinylid_num_languages(model);
  float *scores = calloc(languages, sizeof(float));
  if (speech && scores && languages && !tinylid_set_vad(model, DATA(vad), SIZE(vad))) {
    int64_t n = tinylid_speech(model, DATA(pcm), count, speech);
    if (n == 0) {
      result = (*env)->NewStringUTF(env, "");
    } else if (n > 0 && !tinylid_predict(model, speech, n, 16000, 1, scores)) {
      uint32_t best = 0;
      for (uint32_t i = 1; i < languages; i++) {
        if (scores[i] > scores[best]) best = i;
      }
      result = (*env)->NewStringUTF(env, tinylid_language(model, best));
    }
  }
  free(scores);
  free(speech);
  tinylid_free(model);
  return result;
}

// Keep ownership entirely within this call. The managed callback can cancel between pieces.
JNIEXPORT jboolean JNICALL JNI(recognize)(JNIEnv *env, jobject self, jobject pack, jobject vad,
                                          jobject pcm, jstring language) {
  if (SIZE(pack) <= 0 || SIZE(vad) <= 0 || SIZE(pcm) <= 0) return JNI_FALSE;
  jmethodID onWords = (*env)->GetMethodID(env, (*env)->GetObjectClass(env, self), "onWords", "([BF)Z");
  if (!onWords) return JNI_FALSE;

  tinyasr_models *model = tinyasr_load(DATA(pack), SIZE(pack), DATA(vad), SIZE(vad), NULL, 0);
  if (!model) return JNI_FALSE;
  tinyasr_set_threads(model, 2);
  const char *code = (*env)->GetStringUTFChars(env, language, NULL);
  tinyasr_file *file = NULL;
  if (code) {
    file = tinyasr_file_new(model, DATA(pcm), SIZE(pcm) / sizeof(float), code, 0);
    (*env)->ReleaseStringUTFChars(env, language, code);
  }
  jboolean ok = file != NULL;
  const char *words;
  while (ok && (words = tinyasr_file_next(file))) {
    size_t length = strlen(words);
    jbyteArray bytes = (*env)->NewByteArray(env, length);
    if (!bytes) {
      ok = JNI_FALSE;
      break;
    }
    (*env)->SetByteArrayRegion(env, bytes, 0, length, (const jbyte *) words);
    ok = (*env)->CallBooleanMethod(env, self, onWords, bytes, tinyasr_file_progress(file));
    (*env)->DeleteLocalRef(env, bytes);
    if ((*env)->ExceptionCheck(env)) break;
  }
  tinyasr_file_free(file);
  tinyasr_free(model);
  return ok;
}
