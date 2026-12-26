/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio.transcription

import android.app.Application
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ModelDownloadTextTest {
  private fun labels(locale: Locale): ModelDownloadText {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val config = Configuration(app.resources.configuration).apply { setLocale(locale) }
    return ModelDownloadText(app.createConfigurationContext(config))
  }

  private val detectors = listOf(SpeechModel.vad, SpeechModel.detector)
  private val total = detectors.sumOf { it.bytes }

  @Test
  fun `detector prompts match the missing files in the UI locale`() {
    val english = labels(Locale.ENGLISH)
    val french = labels(Locale.FRENCH)
    val both = VoiceNoteTranscriber.NeedsDownload(detectors, null)
    assertTrue(english.consent(both).contains("5.8 MB from Hugging Face (speech and language detection)"))
    assertTrue(french.consent(both).contains("5,8 Mo depuis Hugging Face (détection de la parole et de la langue)"))
    val speech = VoiceNoteTranscriber.NeedsDownload(listOf(SpeechModel.vad), null)
    val language = VoiceNoteTranscriber.NeedsDownload(listOf(SpeechModel.detector), null)
    assertTrue(english.consent(speech).contains("1.9 MB from Hugging Face (speech detection)"))
    assertTrue(french.consent(language).contains("3,9 Mo depuis Hugging Face (détection de la langue)"))
  }

  @Test
  fun `displayed detector changes at the cumulative byte offset`() {
    val french = labels(Locale.FRENCH)
    val first = TranscriptionProgress.Downloading(SpeechModel.vad, SpeechModel.vad.bytes, total)
    val next = first.copy(model = SpeechModel.detector)
    assertTrue(french.downloading(first).contains("détection de la parole\n1,9 Mo sur 5,8 Mo · 33"))
    assertTrue(french.downloading(next).contains("détection de la langue\n1,9 Mo sur 5,8 Mo · 33"))
    assertTrue(labels(Locale.ENGLISH).downloading(next).contains("language detection\n1.9 MB of 5.8 MB · 33%"))
  }

  @Test
  fun `detected language is separate from the actual selected pack`() {
    val french = labels(Locale.FRENCH)
    val english = labels(Locale.ENGLISH)
    val fr = checkNotNull(SpeechModel.forLanguage("fr"))
    val consent = VoiceNoteTranscriber.NeedsDownload(listOf(fr), "fr")
    assertTrue(french.consent(consent).startsWith("Langue détectée · français\nTélécharger 32,3 Mo"))
    assertTrue(french.consent(consent).contains("modèle français et allemand"))
    val step = TranscriptionProgress.Downloading(fr, fr.bytes, fr.bytes)
    assertTrue(french.downloading(step).contains("modèle français et allemand\n32,3 Mo sur 32,3 Mo"))
    assertTrue(english.downloading(step).contains("French and German language pack"))
    val pack = checkNotNull(SpeechModel.forLanguage("en"))
    val en = VoiceNoteTranscriber.NeedsDownload(listOf(pack), "en")
    assertTrue(english.consent(en).contains("English, Spanish, Italian, and Portuguese language pack"))
    assertTrue(french.consent(en).contains("anglais, espagnol, italien et portugais"))
    val alternate = checkNotNull(SpeechModel.forLanguage("ru"))
    assertTrue(english.downloading(step.copy(model = alternate)).contains("English, Russian, and Ukrainian"))
  }
}
