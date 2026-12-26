/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.core.view.children
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.thoughtcrime.securesms.BuildConfig
import org.thoughtcrime.securesms.MainActivity
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.attachments.UriAttachment
import org.thoughtcrime.securesms.conversation.ConversationIntents
import org.thoughtcrime.securesms.conversation.ConversationItem
import org.thoughtcrime.securesms.database.AttachmentTable
import org.thoughtcrime.securesms.database.MessageTestHelper
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.dependencies.AppDependencies
import org.thoughtcrime.securesms.mms.OutgoingMessage
import org.thoughtcrime.securesms.recipients.Recipient
import org.thoughtcrime.securesms.testing.SignalActivityRule
import org.thoughtcrime.securesms.util.MediaUtil

/** Opt-in, isolated instrumentation test. Uses a public fixture and local test records, never the send path. */
@RunWith(AndroidJUnit4::class)
class VoiceNoteTranscriptTest {
  @get:Rule
  val harness = SignalActivityRule(othersCount = 1)

  private val instrumentation = InstrumentationRegistry.getInstrumentation()

  @Test
  fun sentAndReceivedVoiceNotes() {
    assumeTrue(BuildConfig.LOCAL_VOICE_NOTES)
    val data = instrumentation.context.assets.open("jfk.aac").use { it.readBytes() }
    val recipient = Recipient.resolved(harness.others.first())
    SignalDatabase.recipients.setProfileSharing(recipient.id, true)
    val thread = SignalDatabase.threads.getOrCreateThreadIdFor(recipient)
    val incoming = MessageTestHelper.insertIncoming(from = recipient.id, attachments = listOf(attachment(data)))
    val outgoing = MessageTestHelper.insert(
      OutgoingMessage(recipient, System.currentTimeMillis(), isSecure = true, attachments = listOf(attachment(data))),
      thread
    )
    SignalDatabase.messages.markAsSent(outgoing)

    val conversation = ConversationIntents.createBuilder(harness.context, recipient.id, -1L).blockingGet().build()
    val activity = instrumentation.startActivitySync(
      Intent(harness.context, MainActivity::class.java).apply {
        action = ConversationIntents.ACTION
        putExtras(conversation)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    )
    try {
      for (id in listOf(outgoing, incoming)) {
        var started = false
        await {
          val recycler = activity.findViewById<RecyclerView>(R.id.conversation_item_recycler) ?: return@await false
          val item = recycler.children.filterIsInstance<ConversationItem>().firstOrNull { it.conversationMessage.messageRecord.id == id } ?: return@await false
          val toggle = item.findViewById<View>(R.id.transcript_toggle) ?: return@await false
          if (!toggle.isShown) return@await false
          val action = item.findViewById<Button>(R.id.transcript_action)
          val text = item.findViewById<TextView>(R.id.transcript_details)
          when (toggle.contentDescription) {
            activity.getString(R.string.VoiceNoteTranscript__transcribe) -> {
              check(!started && text.visibility == View.GONE)
              started = true
              toggle.performClick()
            }
            activity.getString(R.string.VoiceNoteTranscript__hide) -> {
              check(text.isShown && text.text.contains("country", ignoreCase = true))
              check(item.findViewById<View>(R.id.play).isShown)
              toggle.performClick()
              check(text.text.isEmpty() && text.visibility == View.GONE)
              return@await true
            }
            else -> if (action.isShown) {
              when (action.text) {
                activity.getString(R.string.TransferControlView__download) -> action.performClick()
                activity.getString(R.string.VoiceNoteTranscript__retry) -> error("Transcription failed")
              }
            }
          }
          false
        }
      }
    } finally {
      instrumentation.runOnMainSync { activity.finish() }
    }
  }

  private fun attachment(data: ByteArray): UriAttachment {
    val uri = AppDependencies.blobs.forData(data).createForSingleSessionInMemory()
    return UriAttachment(uri, MediaUtil.AUDIO_AAC, AttachmentTable.TRANSFER_PROGRESS_DONE, data.size.toLong(), null, true, false, false, false, null, null, null, null, null, null)
  }

  private fun await(condition: () -> Boolean) {
    val deadline = SystemClock.elapsedRealtime() + 120000
    while (SystemClock.elapsedRealtime() < deadline) {
      val result = java.util.concurrent.FutureTask(condition)
      instrumentation.runOnMainSync(result)
      if (result.get()) return
      SystemClock.sleep(100)
    }
    error("Voice note did not expand")
  }
}
