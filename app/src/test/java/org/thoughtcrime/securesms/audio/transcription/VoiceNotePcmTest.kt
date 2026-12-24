/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio.transcription

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.thoughtcrime.securesms.audio.AudioWaveFormGenerator.PcmFormat
import java.nio.ShortBuffer

class VoiceNotePcmTest {
  @Test
  fun `Signal recorder samples retain their duration across chunk boundaries`() {
    val sink = VoiceNotePcm(1_000_000, PcmFormat(44100, 1), Job())
    repeat(100) { sink.append(ShortBuffer.wrap(ShortArray(441) { 16384 })) }
    val pcm = sink.samples().asFloatBuffer()
    assertEquals(16000, pcm.remaining())
    while (pcm.hasRemaining()) assertEquals(0.5f, pcm.get(), 0.00001f)
  }

  @Test
  fun `stereo channels are averaged and low rates are upsampled`() {
    val sink = VoiceNotePcm(1_000_000, PcmFormat(8000, 2), Job())
    sink.append(ShortBuffer.wrap(shortArrayOf(-16384, 16384)))
    val pcm = sink.samples().asFloatBuffer()
    assertEquals(2, pcm.remaining())
    assertEquals(0f, pcm.get(), 0f)
  }

  @Test
  fun `cancellation and oversized recordings abort decoding`() {
    val job = Job()
    val sink = VoiceNotePcm(1_000_000, PcmFormat(16000, 1), job)
    job.cancel()
    assertThrows(CancellationException::class.java) { sink.append(ShortBuffer.allocate(32)) }
    assertThrows(VoiceNotePcm.TooLong::class.java) { VoiceNotePcm(Long.MAX_VALUE, PcmFormat(16000, 1), Job()) }
  }
}
