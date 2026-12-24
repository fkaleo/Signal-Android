/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio.transcription

import org.signal.core.models.database.AttachmentId
import org.thoughtcrime.securesms.attachments.DatabaseAttachment
import org.thoughtcrime.securesms.audio.AudioWaveFormGenerator
import org.thoughtcrime.securesms.database.AttachmentTable
import org.thoughtcrime.securesms.database.SignalDatabase
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.database.model.MmsMessageRecord
import org.thoughtcrime.securesms.jobs.AttachmentBackfill
import org.thoughtcrime.securesms.util.isScheduled
import org.thoughtcrime.securesms.video.videoconverter.mediadatasource.MediaDataSourceMediaInput
import java.io.File

/** Bind to the actual local attachment, never a draft, quote, URI supplied by another app or partial file. */
internal data class VoiceNote(
  val messageId: Long,
  val threadId: Long,
  val dateSent: Long,
  val attachmentId: AttachmentId,
  private val dataHash: String?,
  val expiresAt: Long
) {
  companion object {
    fun from(record: MessageRecord?): VoiceNote? {
      val audio = (record as? MmsMessageRecord)?.slideDeck?.audioSlide?.asAttachment()
      return from(record, audio as? DatabaseAttachment)
    }

    private fun from(record: MessageRecord?, audio: DatabaseAttachment?): VoiceNote? {
      if (record !is MmsMessageRecord || record.isInMemoryMessageRecord || !record.isSecure || record.isViewOnce || record.isRemoteDelete ||
        record.isPending || record.isFailed || record.isScheduled() || record.latestRevisionId != null
      ) return null
      if (audio == null || !audio.voiceNote || audio.quote || !audio.hasData || audio.mmsId != record.id ||
        !audio.attachmentId.isValid || audio.transferState != AttachmentTable.TRANSFER_PROGRESS_DONE ||
        AttachmentBackfill.isAwaitingBackfill(audio.attachmentId)
      ) return null

      if (record.expiresIn > 0 && record.expireStarted <= 0) return null
      val expiry = if (record.expiresIn > 0) record.expireStarted + record.expiresIn else Long.MAX_VALUE
      if (expiry <= System.currentTimeMillis()) return null
      return VoiceNote(record.id, record.threadId, record.dateSent, audio.attachmentId, audio.dataHash, expiry)
    }
  }

  fun transcriber(directory: File): VoiceNoteTranscriber {
    return VoiceNoteTranscriber(directory, ::isCurrent) { job ->
      val data = SignalDatabase.attachments.mediaDataSourceFor(attachmentId, allowReadingFromTempFile = false)
        ?: throw VoiceNoteTranscriber.Gone()
      AudioWaveFormGenerator.decode(MediaDataSourceMediaInput(data)) { duration, format ->
        VoiceNotePcm(duration, format, job)
      }.samples()
    }
  }

  fun isCurrent(): Boolean {
    val record = SignalDatabase.messages.getMessageRecordOrNull(messageId)
    val audio = SignalDatabase.attachments.getAttachment(attachmentId)
    return this == from(record, audio)
  }
}
