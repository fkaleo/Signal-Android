/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio.transcription

import androidx.annotation.Keep
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.ByteBuffer

/** A single local inference. All buffers are direct, with capacity equal to the payload size. */
@Keep
internal class TinyAsr(private val progress: (Int) -> Boolean) {
  private val text = StringBuilder()

  init {
    System.loadLibrary("signal_tinyasr")
  }

  external fun detect(lid: ByteBuffer, vad: ByteBuffer, pcm: ByteBuffer): String?

  private external fun recognize(pack: ByteBuffer, vad: ByteBuffer, pcm: ByteBuffer, language: String): Boolean

  private fun onWords(bytes: ByteArray, fraction: Float): Boolean {
    if (!progress((fraction * 100).toInt())) return false
    for (element in Json.parseToJsonElement(bytes.decodeToString()).jsonArray) {
      val word = element.jsonObject
      if (text.isNotEmpty() && word["join"]?.jsonPrimitive?.content != "true") text.append(' ')
      text.append(word.getValue("text").jsonPrimitive.content)
    }
    return true
  }

  fun transcribe(pack: ByteBuffer, vad: ByteBuffer, pcm: ByteBuffer, language: String): String {
    check(recognize(pack, vad, pcm, language))
    return text.toString().trim()
  }
}
