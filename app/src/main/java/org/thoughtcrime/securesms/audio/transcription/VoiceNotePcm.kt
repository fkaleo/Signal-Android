/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio.transcription

import android.media.MediaCodec
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import org.thoughtcrime.securesms.audio.AudioWaveFormGenerator.PcmFormat
import org.thoughtcrime.securesms.audio.AudioWaveFormGenerator.PcmSink
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer

/** Downmix and integrate PCM frames over each 16 kHz sample period, including across codec buffers. */
internal class VoiceNotePcm(durationUs: Long, override var pcmFormat: PcmFormat, private val job: Job) : PcmSink {
  companion object {
    private const val RATE = 16000
    private const val MAX_SECONDS = 300
  }

  class TooLong : Exception()

  private val audio: ByteBuffer
  private var phase = 0
  private var sum = 0f

  init {
    if (durationUs > MAX_SECONDS * 1_000_000L) throw TooLong()
    require(durationUs > 0)
    val seconds = minOf(durationUs / 1_000_000L + 2, MAX_SECONDS.toLong())
    audio = ByteBuffer.allocateDirect(seconds.toInt() * RATE * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
  }

  override fun onTimeout() {
    throw IOException("Audio decoder stalled")
  }

  override fun accumulate(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
    val data = buffer.duplicate().order(ByteOrder.nativeOrder())
    data.limit(info.offset + info.size)
    data.position(info.offset)
    append(data.asShortBuffer())
  }

  fun append(input: ShortBuffer) {
    job.ensureActive()
    val (rate, channels) = pcmFormat
    require(rate in 8000..192000 && channels in 1..8)
    if (phase >= rate) throw IOException("Audio sample rate changed")
    while (input.remaining() >= channels) {
      var frame = 0
      repeat(channels) { frame += input.get() }
      var remaining = RATE
      while (remaining > 0) {
        val weight = minOf(remaining, rate - phase)
        sum += frame.toFloat() * weight
        phase += weight
        remaining -= weight
        if (phase == rate) {
          if (!audio.hasRemaining()) throw TooLong()
          audio.putFloat(sum / (32768f * channels * rate))
          phase = 0
          sum = 0f
        }
      }
    }
  }

  fun samples(): ByteBuffer {
    audio.flip()
    return audio.slice().order(ByteOrder.nativeOrder())
  }
}
