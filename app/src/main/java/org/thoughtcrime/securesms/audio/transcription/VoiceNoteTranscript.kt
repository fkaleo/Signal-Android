/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio.transcription

import android.content.res.ColorStateList
import android.view.ViewStub
import android.widget.ImageButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.components.AudioView
import org.thoughtcrime.securesms.database.DatabaseObserver
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.keyvalue.SignalStore

/** Keep the expanded row bound to the original message, attachment and expiry. */
class VoiceNoteTranscript(audio: AudioView) {
  private val toggle = audio.findViewById<ImageButton>(R.id.transcript_toggle)
  private val controller = TranscriptController(toggle, audio.findViewById<ViewStub>(R.id.voice_note_transcript_stub), observe = ::observe)

  fun bind(record: MessageRecord?, color: Int) {
    toggle.imageTintList = ColorStateList.valueOf(color)
    controller.bind(VoiceNote.from(record), color, SignalStore.settings.messageFontSize.toFloat())
  }

  fun collapse() = controller.collapse()

  private fun observe(scope: CoroutineScope, source: VoiceNote): () -> Unit {
    val listener = DatabaseObserver.Observer {
      scope.launch {
        val current = withContext(Dispatchers.IO) {
          try {
            source.isCurrent()
          } catch (_: Exception) {
            false
          }
        }
        if (!current) controller.remove()
      }
    }
    val messageObserver = DatabaseObserver.MessageObserver { if (it.id == source.messageId) listener.onChanged() }
    AppDependencies.databaseObserver.apply {
      registerVerboseConversationObserver(source.threadId, listener)
      registerConversationDeleteObserver(source.threadId, listener)
      registerAttachmentUpdatedObserver(listener)
      registerMessageUpdateObserver(messageObserver)
    }
    if (source.expiresAt != Long.MAX_VALUE) {
      scope.launch {
        delay(source.expiresAt - System.currentTimeMillis())
        controller.remove()
      }
    }
    return {
      AppDependencies.databaseObserver.unregisterObserver(listener)
      AppDependencies.databaseObserver.unregisterObserver(messageObserver)
    }
  }
}
