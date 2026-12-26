/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio.transcription

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.thoughtcrime.securesms.audio.AudioWaveFormGenerator.PcmFormat
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ShortBuffer

class VoiceNotePcmTest {
  @Test
  fun `Signal recorder samples retain their duration across chunk boundaries`() {
    val progress = mutableListOf<Int>()
    VoiceNotePcm(Job()) { block, percent ->
      progress.add(percent)
      val pcm = block.asFloatBuffer()
      assertEquals(8000, pcm.remaining())
      while (pcm.hasRemaining()) assertEquals(0.5f, pcm.get(), 0.00001f)
      false
    }.use { sink ->
      sink.begin(1_000_000, PcmFormat(44100, 1))
      repeat(100) { sink.append(ShortBuffer.wrap(ShortArray(441) { 16384 })) }
      sink.flush()
    }
    assertEquals(listOf(50, 99), progress)
  }

  @Test
  fun `stereo channels are averaged and the upsampled final block is sent once`() {
    var count = 0
    VoiceNotePcm(Job()) { block, _ ->
      val pcm = block.asFloatBuffer()
      assertEquals(2, pcm.remaining())
      assertEquals(0f, pcm.get(), 0f)
      assertEquals(0f, pcm.get(), 0f)
      count++
      false
    }.use { sink ->
      sink.begin(1_000_000, PcmFormat(8000, 2))
      sink.append(ShortBuffer.wrap(shortArrayOf(-16384, 16384)))
      sink.flush()
      sink.flush()
    }
    assertEquals(1, count)
  }

  @Test
  fun `more than 16 MiB of PCM uses one fixed block regardless of duration metadata`() {
    val second = ShortBuffer.wrap(ShortArray(44100) { 16384 })
    var block: ByteBuffer? = null
    var count = 0
    VoiceNotePcm(Job()) { pcm, percent ->
      if (block == null) block = pcm
      assertSame(block, pcm)
      assertTrue(pcm.isDirect)
      assertEquals(32000, pcm.remaining())
      assertEquals(0, percent)
      count++
      false
    }.use { sink ->
      sink.begin(Long.MAX_VALUE, PcmFormat(44100, 1))
      repeat(330) {
        second.rewind()
        sink.append(second)
      }
      sink.flush()
      assertFalse(sink.complete)
    }
    assertEquals(660, count)
    assertEquals(0f, block!!.getFloat(0), 0f)
  }

  @Test
  fun `a completed detector stops within a codec buffer even with understated duration`() {
    val pcm = ShortBuffer.allocate(32000)
    VoiceNotePcm(Job()) { _, percent ->
      assertEquals(99, percent)
      true
    }.use { sink ->
      sink.begin(1, PcmFormat(16000, 1))
      sink.append(pcm)
      sink.flush()
      assertTrue(sink.complete)
      assertEquals(8000, pcm.position())
    }
  }

  @Test
  fun `cancellation during a push and stalled decoding never return a partial result`() {
    val job = Job()
    VoiceNotePcm(job) { _, _ ->
      job.cancel()
      false
    }.use { sink ->
      sink.begin(1_000_000, PcmFormat(16000, 1))
      val pcm = ShortBuffer.allocate(32000)
      assertThrows(CancellationException::class.java) { sink.append(pcm) }
      assertEquals(8000, pcm.position())
      assertThrows(CancellationException::class.java) { sink.checkActive() }
      assertThrows(IOException::class.java) { sink.onTimeout() }
    }
  }
}
