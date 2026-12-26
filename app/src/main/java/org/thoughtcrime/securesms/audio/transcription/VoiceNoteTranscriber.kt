/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio.transcription

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal sealed interface TranscriptionProgress {
  data class Downloading(val model: SpeechModel, val bytes: Long, val total: Long) : TranscriptionProgress {
    val percent get() = (100 * bytes / total).toInt()
  }
  data class Detecting(val percent: Int) : TranscriptionProgress
  data class Transcribing(val percent: Int) : TranscriptionProgress
}

/** Serialize model loads and inference. Consent is scoped to specific missing files and a single tap. */
internal class VoiceNoteTranscriber(
  private val directory: File,
  private val valid: () -> Boolean,
  private val decode: (VoiceNotePcm) -> Unit
) {
  companion object {
    private val mutex = Mutex()
  }

  class Gone : Exception()
  class NoSpeech : Exception()
  class Unsupported : Exception()
  class DownloadFailed : Exception()
  class NeedsDownload(val models: List<SpeechModel>, val language: String?) : Exception()

  suspend fun run(approved: List<SpeechModel>, progress: (TranscriptionProgress) -> Unit): String = withContext(Dispatchers.IO) {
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
        downloadMissing(missing, ::checkCurrent, store::download, progress)
      }

      checkCurrent()
      prepare(listOf(SpeechModel.vad, SpeechModel.detector))
      checkCurrent()
      val vad = store.read(SpeechModel.vad)

      // Reopen the protected source for recognition. The first pass can stop
      // after 30 seconds of speech, even if that speech starts late in the note.
      fun pass(model: SpeechModel, language: String?): String {
        fun report(percent: Int) {
          progress(if (language == null) TranscriptionProgress.Detecting(percent) else TranscriptionProgress.Transcribing(percent))
        }
        val weights = store.read(model)
        checkCurrent()
        report(0)
        return TinyAsr(weights, vad, language).use { engine ->
          var lastCheck = System.nanoTime()
          VoiceNotePcm(job) { pcm, percent ->
            if (System.nanoTime() - lastCheck >= 1_000_000_000L) {
              checkCurrent()
              lastCheck = System.nanoTime()
            }
            val complete = engine.push(pcm)
            job.ensureActive()
            report(percent)
            complete
          }.use { sink ->
            decode(sink)
            sink.flush()
          }
          checkCurrent()
          val result = engine.finish()
          checkCurrent()
          result
        }
      }

      val language = pass(SpeechModel.detector, null)
      if (language.isEmpty() || language == "nospeech") throw NoSpeech()
      val pack = SpeechModel.forLanguage(language, store::installed) ?: throw Unsupported()
      prepare(listOf(pack), language)
      checkCurrent()
      val text = pass(pack, language)
      if (text.isBlank()) throw NoSpeech()
      progress(TranscriptionProgress.Transcribing(100))
      text
    }
  }
}

/** One byte counter per approval. Only a verified file contributes its final byte. */
internal fun downloadMissing(
  missing: List<SpeechModel>,
  checkCurrent: () -> Unit,
  download: (SpeechModel, (Long) -> Unit) -> Unit,
  progress: (TranscriptionProgress.Downloading) -> Unit
) {
  val total = missing.sumOf { it.bytes }
  var completed = 0L
  for (model in missing) {
    checkCurrent()
    progress(TranscriptionProgress.Downloading(model, completed, total))
    try {
      download(model) { bytes -> progress(TranscriptionProgress.Downloading(model, completed + bytes, total)) }
    } catch (_: IOException) {
      throw VoiceNoteTranscriber.DownloadFailed()
    }
    completed += model.bytes
    progress(TranscriptionProgress.Downloading(model, completed, total))
  }
}
