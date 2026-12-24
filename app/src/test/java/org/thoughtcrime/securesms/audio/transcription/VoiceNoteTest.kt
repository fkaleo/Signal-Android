/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio.transcription

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.signal.core.models.recipients.RecipientId
import org.thoughtcrime.securesms.attachments.DatabaseAttachment
import org.thoughtcrime.securesms.database.AttachmentTable
import org.thoughtcrime.securesms.database.FakeMessageRecords.buildDatabaseAttachment
import org.thoughtcrime.securesms.database.FakeMessageRecords.buildMediaMmsMessageRecord
import org.thoughtcrime.securesms.database.MessageTypes
import org.thoughtcrime.securesms.mms.AudioSlide
import org.thoughtcrime.securesms.mms.SlideDeck
import org.thoughtcrime.securesms.testutil.MockAppDependenciesRule

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
class VoiceNoteTest {
  @get:Rule
  val appDependencies = MockAppDependenciesRule()

  private val inbox = MessageTypes.BASE_INBOX_TYPE or MessageTypes.SECURE_MESSAGE_BIT

  @Test
  fun `sent and received voice notes are bound to their message`() {
    for (type in listOf(inbox, MessageTypes.BASE_SENT_TYPE or MessageTypes.SECURE_MESSAGE_BIT)) {
      val message = buildMediaMmsMessageRecord(mailbox = type, slideDeck = deck())
      assertEquals(message.id, VoiceNote.from(message)?.messageId)
    }
  }

  @Test
  fun `disappearing notes require a running timer and retain the original deadline`() {
    val now = System.currentTimeMillis()
    fun voice(start: Long) = VoiceNote.from(buildMediaMmsMessageRecord(mailbox = inbox, slideDeck = deck(), expiresIn = 60000, expireStarted = start))

    assertNull(voice(0))
    assertNull(voice(now - 60000))
    assertEquals(now + 60000, voice(now)?.expiresAt)
  }

  @Test
  fun `protected or unavailable messages are ineligible`() {
    assertNull(VoiceNote.from(buildMediaMmsMessageRecord(mailbox = inbox, slideDeck = deck(), viewOnce = true)))
    assertNull(VoiceNote.from(buildMediaMmsMessageRecord(mailbox = inbox, slideDeck = deck(), deletedBy = RecipientId.from(1))))
    assertNull(VoiceNote.from(buildMediaMmsMessageRecord(mailbox = MessageTypes.BASE_INBOX_TYPE, slideDeck = deck())))
    for (type in listOf(MessageTypes.BASE_SENDING_TYPE, MessageTypes.BASE_SENT_FAILED_TYPE)) {
      assertNull(VoiceNote.from(buildMediaMmsMessageRecord(mailbox = type or MessageTypes.SECURE_MESSAGE_BIT, slideDeck = deck())))
    }
  }

  @Test
  fun `rejects partial, missing, quoted, unrelated and ordinary audio`() {
    fun voice(attachment: DatabaseAttachment) = VoiceNote.from(buildMediaMmsMessageRecord(mailbox = inbox, slideDeck = deck(attachment)))

    assertNull(voice(buildDatabaseAttachment(voiceNote = true, transferProgress = AttachmentTable.TRANSFER_PROGRESS_STARTED)))
    assertNull(voice(buildDatabaseAttachment(voiceNote = true, hasData = false)))
    assertNull(voice(buildDatabaseAttachment(voiceNote = true, quote = true)))
    assertNull(voice(buildDatabaseAttachment(voiceNote = true, mmsId = 2)))
    assertNull(voice(buildDatabaseAttachment(voiceNote = false)))
  }

  private fun deck(attachment: DatabaseAttachment = buildDatabaseAttachment(contentType = "audio/aac", voiceNote = true)) =
    SlideDeck().apply { addSlide(AudioSlide(attachment)) }
}
