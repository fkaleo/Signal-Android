/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio.transcription

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class VoiceNoteTranscriberTest {
  @get:Rule val folder = TemporaryFolder()

  @Test
  fun `transcribe requires approval before fetching tools or reading audio`() {
    val transcriber = VoiceNoteTranscriber(folder.root, { true }) { error("Unexpected decode") }
    val request = assertThrows(VoiceNoteTranscriber.NeedsDownload::class.java) {
      runBlocking { transcriber.run(emptyList()) { error("Unexpected progress") } }
    }
    assertEquals(listOf(SpeechModel.vad, SpeechModel.detector), request.models)
    assertEquals(0, folder.root.listFiles()!!.size)
  }

  @Test
  fun `deleted note cannot trigger model download even after approval`() {
    val transcriber = VoiceNoteTranscriber(folder.root, { false }) { error("Unexpected decode") }
    assertThrows(VoiceNoteTranscriber.Gone::class.java) {
      runBlocking { transcriber.run(listOf(SpeechModel.detector, SpeechModel.vad)) { error("Unexpected progress") } }
    }
  }

  @Test
  fun `approval for only one missing file never initiates either download`() {
    val transcriber = VoiceNoteTranscriber(folder.root, { true }) { error("Unexpected decode") }
    val request = assertThrows(VoiceNoteTranscriber.NeedsDownload::class.java) {
      runBlocking { transcriber.run(listOf(SpeechModel.detector)) { error("Unexpected progress") } }
    }
    assertEquals(listOf(SpeechModel.vad, SpeechModel.detector), request.models)
    assertEquals(0, folder.root.listFiles()!!.size)
  }

  @Test
  fun `download totals span only the missing files and preserve the handoff byte`() {
    val tools = listOf(SpeechModel.vad, SpeechModel.detector)
    for (missing in listOf(tools, tools.take(1), tools.drop(1), listOfNotNull(SpeechModel.forLanguage("fr")))) {
      val events = mutableListOf<TranscriptionProgress.Downloading>()
      downloadMissing(missing, {}, { model, write -> write(model.bytes / 2) }, events::add)
      val total = missing.sumOf { it.bytes }
      assertEquals(missing, events.map { it.model }.distinct())
      assertTrue(events.all { it.total == total })
      assertTrue(events.zipWithNext().all { (a, b) -> a.bytes <= b.bytes && a.percent <= b.percent })
      assertEquals(0L, events.first().bytes)
      assertEquals(total, events.last().bytes)
      assertEquals(100, events.last().percent)
      if (missing.size == 2) {
        assertEquals(5814857L, total)
        assertEquals(SpeechModel.vad.bytes, events.first { it.model == SpeechModel.detector }.bytes)
        assertEquals(33, events.first { it.model == SpeechModel.detector }.percent)
      }
    }
  }

  @Test
  fun `failed verification and cancellation never advance to the next file`() {
    for (failure in listOf(IOException(), CancellationException())) {
      val events = mutableListOf<TranscriptionProgress.Downloading>()
      val expected = if (failure is IOException) VoiceNoteTranscriber.DownloadFailed::class.java else CancellationException::class.java
      assertThrows(expected) {
        downloadMissing(listOf(SpeechModel.vad, SpeechModel.detector), {}, { model, write ->
          write(model.bytes - 1)
          throw failure
        }, events::add)
      }
      assertTrue(events.all { it.model == SpeechModel.vad && it.bytes < SpeechModel.vad.bytes })
    }
  }

  @Test
  fun `corrupt cache entry of the right length is rejected`() {
    val model = SpeechModel.vad
    File(folder.root, model.sha256).writeBytes(ByteArray(model.bytes.toInt()))
    assertFalse(SpeechModels(folder.root, Job()).cached(model))
  }

  @Test
  fun `language selection reuses shared packs and never interpolates untrusted codes`() {
    assertEquals("en-es-it-pt.tzf.gz", SpeechModel.forLanguage("en")?.file)
    assertSame(SpeechModel.forLanguage("en"), SpeechModel.forLanguage("es"))
    val russian = SpeechModel.forLanguage("ru")
    assertSame(russian, SpeechModel.forLanguage("en") { it == russian })
    assertEquals("fr-de.tzf.gz", SpeechModel.forLanguage("fr") { it == russian }?.file)
    assertEquals("fr-de.tzf.gz", SpeechModel.forLanguage("fr")?.file)
    assertSame(SpeechModel.forLanguage("fr"), SpeechModel.forLanguage("de"))
    assertEquals(null, SpeechModel.forLanguage("../en"))
    assertEquals(null, SpeechModel.forLanguage("other"))
  }
}
