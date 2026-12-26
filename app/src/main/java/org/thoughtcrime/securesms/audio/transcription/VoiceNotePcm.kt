/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio.transcription

import android.media.MediaCodec
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import org.thoughtcrime.securesms.audio.AudioWaveFormGenerator.PcmFormat
import org.thoughtcrime.securesms.audio.AudioWaveFormGenerator.PcmSink
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer

/** Downmix and resample into a reusable half-second block. Codec boundaries never reset the phase. */
internal class VoiceNotePcm(
  private val job: Job,
  private val consume: (ByteBuffer, Int) -> Boolean
) : PcmSink, Closeable {
  companion object {
    private const val RATE = 16000
    private const val STALL_NANOS = 10_000_000_000L
  }

  override lateinit var pcmFormat: PcmFormat
  override var complete = false
    private set

  private val audio = ByteBuffer.allocateDirect(RATE / 2 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
  private var durationUs = 0L
  private var sent = 0L
  private var phase = 0
  private var sum = 0f
  private var lastOutput = System.nanoTime()

  fun begin(durationUs: Long, format: PcmFormat): VoiceNotePcm {
    require(durationUs > 0)
    this.durationUs = durationUs
    pcmFormat = format
    lastOutput = System.nanoTime()
    return this
  }

  override fun checkActive() {
    job.ensureActive()
    if (System.nanoTime() - lastOutput >= STALL_NANOS) onTimeout()
  }

  override fun onTimeout(): Nothing = throw IOException("Audio decoder stalled")

  override fun accumulate(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
    val data = buffer.duplicate().order(ByteOrder.nativeOrder())
    data.limit(info.offset + info.size)
    data.position(info.offset)
    append(data.asShortBuffer())
  }

  fun append(input: ShortBuffer) {
    job.ensureActive()
    val (rate, channels) = pcmFormat
    require(rate in 8000..192000 && channels in 1..32 && input.remaining() % channels == 0)
    if (phase >= rate) throw IOException("Audio sample rate changed")
    if (!input.hasRemaining()) return
    while (input.hasRemaining() && !complete) {
      var frame = 0
      repeat(channels) { frame += input.get() }
      var remaining = RATE
      while (remaining > 0 && !complete) {
        val weight = minOf(remaining, rate - phase)
        sum += frame.toFloat() * weight
        phase += weight
        remaining -= weight
        if (phase == rate) {
          audio.putFloat(sum / (32768f * channels * rate))
          phase = 0
          sum = 0f
          if (!audio.hasRemaining()) flush()
        }
      }
    }
    // Inference can take longer than the decoder timeout on a slow device.
    lastOutput = System.nanoTime()
  }

  fun flush() {
    job.ensureActive()
    if (audio.position() == 0 || complete) return
    audio.flip()
    sent += audio.remaining() / Float.SIZE_BYTES
    val percent = (sent * 100_000_000.0 / RATE / durationUs).toInt().coerceIn(0, 99)
    complete = consume(audio, percent)
    job.ensureActive()
    audio.clear()
  }

  override fun close() {
    audio.clear()
    while (audio.hasRemaining()) audio.putFloat(0f)
    sum = 0f
  }
}
