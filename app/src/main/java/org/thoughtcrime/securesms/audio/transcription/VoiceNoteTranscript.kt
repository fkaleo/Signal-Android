/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio.transcription

import android.view.ViewStub
import androidx.core.view.isVisible
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.database.DatabaseObserver
import org.thoughtcrime.securesms.database.model.MessageRecord
import org.thoughtcrime.securesms.databinding.VoiceNoteTranscriptBinding
import org.thoughtcrime.securesms.dependencies.AppDependencies
import java.io.File
import java.util.Locale

/** Only the expanded row owns the transcript. Nothing goes into message bodies, saved state or playback. */
class VoiceNoteTranscript(stub: ViewStub) {
  private val binding = VoiceNoteTranscriptBinding.bind(stub.inflate())
  private val context = binding.root.context
  private var note: VoiceNote? = null
  private var session: CoroutineScope? = null
  private var observer: DatabaseObserver.Observer? = null
  private var messageObserver: DatabaseObserver.MessageObserver? = null

  init {
    binding.transcriptCancel.setOnClickListener { collapse() }
  }

  fun bind(record: MessageRecord?, color: Int) {
    val next = VoiceNote.from(record)
    if (next != note) {
      collapse()
      note = next
    }
    binding.root.isVisible = next != null
    binding.transcriptAction.setTextColor(color)
    binding.transcriptCancel.setTextColor(color)
    binding.transcriptDetails.setTextColor(color)
  }

  fun collapse() {
    session?.cancel()
    session = null
    observer?.let { AppDependencies.databaseObserver.unregisterObserver(it) }
    messageObserver?.let { AppDependencies.databaseObserver.unregisterObserver(it) }
    messageObserver = null
    observer = null
    binding.transcriptDetails.text = null
    binding.transcriptDetails.isVisible = false
    binding.transcriptCancel.isVisible = false
    binding.transcriptAction.setText(R.string.VoiceNoteTranscript__transcribe)
    binding.transcriptAction.setOnClickListener { note?.let { start(it, emptyList()) } }
  }

  private fun remove() {
    collapse()
    note = null
    binding.root.isVisible = false
  }

  private fun start(source: VoiceNote, approved: List<SpeechModel>) {
    collapse()
    if (source.expiresAt <= System.currentTimeMillis()) {
      remove()
      return
    }

    val scope = CoroutineScope(Dispatchers.Main.immediate)
    session = scope
    observe(scope, source)
    binding.transcriptDetails.isVisible = true
    binding.transcriptDetails.setText(R.string.VoiceNoteTranscript__processing)
    binding.transcriptAction.setText(R.string.ConversationActivity_cancel)
    binding.transcriptAction.setOnClickListener { collapse() }

    scope.launch {
      val transcriber = source.transcriber(File(context.cacheDir, "voice-models"))
      try {
        var last: Pair<Boolean, Int>? = null
        val result = transcriber.run(approved) { downloading, percent ->
          val key = downloading to percent
          if (key != last) {
            last = key
            val label = if (downloading) R.string.VoiceNoteTranscript__downloading else R.string.VoiceNoteTranscript__progress
            binding.root.post {
              if (isActive) binding.transcriptDetails.text = context.getString(label, percent)
            }
          }
        }
        if (source.expiresAt <= System.currentTimeMillis()) {
          remove()
          return@launch
        }
        binding.transcriptDetails.text = result
        binding.transcriptAction.setText(R.string.VoiceNoteTranscript__hide)
      } catch (e: CancellationException) {
        throw e
      } catch (_: UnsatisfiedLinkError) {
        ensureActive()
        failure(R.string.VoiceNoteTranscript__failed)
      } catch (e: Exception) {
        ensureActive()
        when (e) {
          is VoiceNoteTranscriber.Gone -> remove()
          is VoiceNoteTranscriber.NeedsDownload -> prompt(source, e)
          is VoiceNotePcm.TooLong -> failure(R.string.VoiceNoteTranscript__too_long, retry = false)
          is VoiceNoteTranscriber.DownloadFailed -> failure(R.string.VoiceNoteTranscript__network)
          is VoiceNoteTranscriber.NoSpeech -> failure(R.string.VoiceNoteTranscript__no_speech, retry = false)
          is VoiceNoteTranscriber.Unsupported -> failure(R.string.VoiceNoteTranscript__unsupported, retry = false)
          else -> failure(R.string.VoiceNoteTranscript__failed)
        }
      }
    }
  }

  private fun observe(scope: CoroutineScope, source: VoiceNote) {
    val listener = DatabaseObserver.Observer {
      scope.launch {
        val current = withContext(Dispatchers.IO) {
          try {
            source.isCurrent()
          } catch (_: Exception) {
            false
          }
        }
        if (!current) remove()
      }
    }
    observer = listener
    AppDependencies.databaseObserver.apply {
      registerVerboseConversationObserver(source.threadId, listener)
      registerConversationDeleteObserver(source.threadId, listener)
      registerAttachmentUpdatedObserver(listener)
      messageObserver = DatabaseObserver.MessageObserver { if (it.id == source.messageId) listener.onChanged() }
        .also { registerMessageUpdateObserver(it) }
    }
    if (source.expiresAt != Long.MAX_VALUE) {
      scope.launch {
        delay(source.expiresAt - System.currentTimeMillis())
        remove()
      }
    }
  }

  private fun prompt(source: VoiceNote, request: VoiceNoteTranscriber.NeedsDownload) {
    val size = (request.models.sumOf { it.bytes } + 999999) / 1000000
    binding.transcriptDetails.text = if (request.language == null) {
      context.getString(R.string.VoiceNoteTranscript__detector, size)
    } else {
      context.getString(R.string.VoiceNoteTranscript__pack, Locale.forLanguageTag(request.language).displayLanguage, size)
    }
    binding.transcriptCancel.isVisible = true
    binding.transcriptAction.setText(R.string.TransferControlView__download)
    binding.transcriptAction.setOnClickListener { start(source, request.models) }
  }

  private fun failure(message: Int, retry: Boolean = true) {
    binding.transcriptDetails.setText(message)
    if (!retry) {
      binding.transcriptAction.setText(R.string.VoiceNoteTranscript__close)
      return
    }
    binding.transcriptCancel.isVisible = true
    binding.transcriptAction.setText(R.string.VoiceNoteTranscript__retry)
    binding.transcriptAction.setOnClickListener { note?.let { start(it, emptyList()) } }
  }
}
