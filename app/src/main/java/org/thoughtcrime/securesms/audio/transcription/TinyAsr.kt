/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio.transcription

import androidx.annotation.Keep
import java.io.Closeable
import java.nio.ByteBuffer

/**
 * One synchronous detector or recognizer, owned by a single decode pass.
 * Cancellation never frees a handle out from under a native call.
 */
@Keep
internal class TinyAsr(model: ByteBuffer, vad: ByteBuffer, language: String?) : Closeable {
  companion object {
    // Bound the final UTF-16 text to 512 KiB before TextView layout.
    private const val MAX_TEXT_CHARS = 256 * 1024

    init {
      System.loadLibrary("signal_tinyasr")
    }
  }

  class OutputTooLarge : Exception()

  private val detecting = language == null
  private val text = StringBuilder()
  private var handle = create(model, vad, language).also { check(it != 0L) }

  private external fun create(model: ByteBuffer, vad: ByteBuffer, language: String?): Long
  private external fun feed(handle: Long, pcm: ByteBuffer?, samples: Int): ByteArray?
  private external fun destroy(handle: Long)

  /** True when TinyLID has enough speech to decide without reading the rest of the file. */
  fun push(pcm: ByteBuffer): Boolean {
    require(pcm.isDirect && pcm.position() == 0 && pcm.remaining() % Float.SIZE_BYTES == 0)
    accept(pcm)
    return detecting && text.isNotEmpty()
  }

  private fun accept(pcm: ByteBuffer?) {
    val bytes = checkNotNull(feed(handle, pcm, (pcm?.remaining() ?: 0) / Float.SIZE_BYTES))
    if (bytes.isEmpty()) return
    val part = bytes.decodeToString()
    if (part.length > MAX_TEXT_CHARS - text.length) throw OutputTooLarge()
    text.append(part)
  }

  fun finish(): String {
    if (!detecting || text.isEmpty()) accept(null)
    return text.toString().trim()
  }

  override fun close() {
    destroy(handle)
    handle = 0
    text.clear()
  }
}
