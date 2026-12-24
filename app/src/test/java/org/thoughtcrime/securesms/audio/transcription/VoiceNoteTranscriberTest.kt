/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio.transcription

import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VoiceNoteTranscriberTest {
  @get:Rule val folder = TemporaryFolder()

  @Test
  fun `transcribe requires approval before fetching tools or reading audio`() {
    val transcriber = VoiceNoteTranscriber(folder.root, { true }) { error("Unexpected decode") }
    val request = assertThrows(VoiceNoteTranscriber.NeedsDownload::class.java) {
      runBlocking { transcriber.run(emptyList()) { _, _ -> error("Unexpected progress") } }
    }
    assertEquals(listOf(SpeechModel.vad, SpeechModel.detector), request.models)
    assertEquals(0, folder.root.listFiles()!!.size)
  }

  @Test
  fun `deleted note cannot trigger model download even after approval`() {
    val transcriber = VoiceNoteTranscriber(folder.root, { false }) { error("Unexpected decode") }
    assertThrows(VoiceNoteTranscriber.Gone::class.java) {
      runBlocking { transcriber.run(listOf(SpeechModel.detector, SpeechModel.vad)) { _, _ -> error("Unexpected progress") } }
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
