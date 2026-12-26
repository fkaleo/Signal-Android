/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio.transcription

import android.content.Context
import androidx.core.os.ConfigurationCompat
import org.thoughtcrime.securesms.R
import java.util.Locale

/** Use the language of this conversation's UI, which can differ from the system locale. */
internal class ModelDownloadText(private val context: Context) {
  private val locale = ConfigurationCompat.getLocales(context.resources.configuration)[0] ?: Locale.ENGLISH

  fun consent(request: VoiceNoteTranscriber.NeedsDownload): String {
    val models = request.models
    val label = if (models.size == 1) label(models.single()) else context.getString(R.string.VoiceNoteTranscript__detectors)
    val prompt = context.getString(R.string.VoiceNoteTranscript__consent, size(models.sumOf { it.bytes }), label)
    return if (request.language == null) prompt else context.getString(R.string.VoiceNoteTranscript__detected, language(request.language), prompt)
  }

  fun downloading(step: TranscriptionProgress.Downloading): String {
    return context.getString(R.string.VoiceNoteTranscript__downloading, label(step.model), size(step.bytes), size(step.total), step.percent)
  }

  private fun size(bytes: Long): String {
    return context.getString(R.string.VoiceNoteTranscript__size, String.format(locale, "%.1f", bytes / 1_000_000.0))
  }

  private fun language(code: String): String = Locale.forLanguageTag(code).getDisplayLanguage(locale)

  private fun label(model: SpeechModel): String {
    return when (model) {
      SpeechModel.vad -> context.getString(R.string.VoiceNoteTranscript__speech)
      SpeechModel.detector -> context.getString(R.string.VoiceNoteTranscript__language)
      else -> {
        val names = model.languages.map(::language)
        val list = when (names.size) {
          1 -> names.single()
          2 -> context.getString(R.string.VoiceNoteTranscript__pair, names.first(), names.last())
          else -> context.getString(R.string.VoiceNoteTranscript__list, names.dropLast(1).joinToString(", "), names.last())
        }
        context.getString(R.string.VoiceNoteTranscript__pack, list)
      }
    }
  }
}
