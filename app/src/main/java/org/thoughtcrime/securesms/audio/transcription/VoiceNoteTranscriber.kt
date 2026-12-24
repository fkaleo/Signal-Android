/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio.transcription

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/** Serialize model loads and inference. Consent is scoped to specific missing files and a single tap. */
internal class VoiceNoteTranscriber(
  private val directory: File,
  private val valid: () -> Boolean,
  private val decode: (Job) -> ByteBuffer
) {
  companion object {
    private val mutex = Mutex()
  }

  class Gone : Exception()
  class NoSpeech : Exception()
  class Unsupported : Exception()
  class DownloadFailed : Exception()
  class NeedsDownload(val models: List<SpeechModel>, val language: String?) : Exception()

  suspend fun run(approved: List<SpeechModel>, progress: (downloading: Boolean, percent: Int) -> Unit): String = withContext(Dispatchers.IO) {
    mutex.withLock {
      val job = coroutineContext.job
      val store = SpeechModels(directory, job)

      fun checkCurrent() {
        job.ensureActive()
        if (!valid()) throw Gone()
      }

      fun prepare(models: List<SpeechModel>, language: String? = null) {
        val missing = models.filterNot(store::cached)
        if (!approved.containsAll(missing)) throw NeedsDownload(missing, language)
        for (model in missing) {
          checkCurrent()
          try {
            store.download(model) { progress(true, it) }
          } catch (_: IOException) {
            throw DownloadFailed()
          }
          progress(false, 0)
        }
      }

      checkCurrent()
      prepare(listOf(SpeechModel.vad, SpeechModel.detector))
      checkCurrent()
      val pcm = decode(job)
      try {
        val engine = TinyAsr { percent ->
          progress(false, percent)
          job.isActive
        }
        val vad = store.read(SpeechModel.vad)
        val language = checkNotNull(engine.detect(store.read(SpeechModel.detector), vad, pcm))
        if (language.isEmpty() || language == "nospeech") throw NoSpeech()
        val pack = SpeechModel.forLanguage(language, store::installed) ?: throw Unsupported()
        checkCurrent()
        prepare(listOf(pack), language)
        checkCurrent()
        val text = engine.transcribe(store.read(pack), vad, pcm, language)
        checkCurrent()
        if (text.isBlank()) throw NoSpeech()
        text
      } finally {
        pcm.clear()
        while (pcm.hasRemaining()) pcm.putFloat(0f)
      }
    }
  }
}
