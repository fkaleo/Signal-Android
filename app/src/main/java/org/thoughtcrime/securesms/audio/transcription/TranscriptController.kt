/*
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.audio.transcription

import android.content.res.ColorStateList
import android.view.ViewStub
import android.widget.ImageButton
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.thoughtcrime.securesms.R
import org.thoughtcrime.securesms.databinding.VoiceNoteTranscriptBinding
import java.io.File

/** Only the expanded row owns the transcript. Nothing goes into saved state or playback. */
internal class TranscriptController(
  private val toggle: ImageButton,
  stub: ViewStub,
  private val label: String? = null,
  private val observe: ((CoroutineScope, VoiceNote) -> () -> Unit)? = null
) {
  private val binding = VoiceNoteTranscriptBinding.bind(stub.inflate())
  private val context = binding.root.context
  private val downloadText = ModelDownloadText(context)
  private val transcribeIcon = toggle.drawable
  private var note: VoiceNote? = null
  private var session: CoroutineScope? = null
  private var stopObserving: (() -> Unit)? = null

  init {
    toggle.setOnClickListener {
      if (session == null) note?.let { start(it, emptyList()) } else collapse()
    }
    binding.transcriptCancel.setOnClickListener { collapse() }
    binding.transcriptPrivacy.setOnClickListener { disclose(!binding.transcriptDisclosure.isVisible) }
  }

  fun bind(next: VoiceNote?, color: Int, textSize: Float = 16f) {
    if (next != note) {
      collapse()
      note = next
    }
    binding.root.isVisible = next != null
    toggle.isVisible = next != null
    binding.transcriptAction.setTextColor(color)
    binding.transcriptCancel.setTextColor(color)
    binding.transcriptPrivacy.setTextColor(color)
    binding.transcriptPrivacy.compoundDrawableTintList = ColorStateList.valueOf(color)
    binding.transcriptProgress.progressTintList = ColorStateList.valueOf(color)
    binding.transcriptProgress.progressBackgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(color, 48))
    binding.transcriptDetails.setTextColor(color)
    binding.transcriptDetails.textSize = textSize
    binding.transcriptDisclosure.setTextColor(color)
    binding.transcriptDisclosure.textSize = textSize
  }

  private fun describe(action: Int) {
    toggle.contentDescription = context.getString(action) + if (label != null) " · $label" else ""
  }

  fun collapse() {
    session?.cancel()
    session = null
    stopObserving?.invoke()
    stopObserving = null
    toggle.setImageDrawable(transcribeIcon)
    describe(R.string.VoiceNoteTranscript__transcribe)
    binding.transcriptDetails.text = null
    binding.transcriptDetails.isVisible = false
    binding.transcriptProgress.isVisible = false
    binding.transcriptPrivacy.isVisible = false
    binding.transcriptDisclosure.isVisible = false
    binding.transcriptCancel.isVisible = false
    binding.transcriptAction.isVisible = false
    binding.transcriptAction.setOnClickListener(null)
  }

  fun remove() {
    collapse()
    note = null
    binding.root.isVisible = false
    toggle.isVisible = false
  }

  private fun start(source: VoiceNote, approved: List<SpeechModel>) {
    collapse()
    if (source.expiresAt <= System.currentTimeMillis()) {
      remove()
      return
    }

    val scope = CoroutineScope(Dispatchers.Main.immediate)
    session = scope
    stopObserving = observe?.invoke(scope, source)
    toggle.setImageResource(R.drawable.symbol_chevron_up_24)
    describe(R.string.VoiceNoteTranscript__close)
    binding.transcriptDetails.isVisible = true
    binding.transcriptDetails.setText(R.string.VoiceNoteTranscript__checking)
    binding.transcriptAction.isVisible = true
    binding.transcriptAction.setText(R.string.ConversationActivity_cancel)
    binding.transcriptAction.setOnClickListener { collapse() }

    scope.launch {
      val transcriber = source.transcriber(File(context.cacheDir, "voice-models"))
      try {
        var last: TranscriptionProgress? = null
        val result = transcriber.run(approved) { step ->
          val previous = last
          // Do not post every network buffer to the main thread. A file change is
          // visible even if the cumulative percentage did not move.
          if (step is TranscriptionProgress.Downloading && previous is TranscriptionProgress.Downloading &&
            step.model == previous.model && step.percent == previous.percent && step.bytes / 100_000 == previous.bytes / 100_000
          ) return@run
          if (step != previous) {
            last = step
            launch { showProgress(step) }
          }
        }
        if (source.expiresAt <= System.currentTimeMillis()) {
          remove()
          return@launch
        }
        binding.transcriptProgress.isVisible = false
        binding.transcriptDetails.text = result
        binding.transcriptAction.isVisible = false
        describe(R.string.VoiceNoteTranscript__hide)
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
          is TinyAsr.OutputTooLarge -> failure(R.string.VoiceNoteTranscript__too_large, retry = false)
          is VoiceNoteTranscriber.DownloadFailed -> failure(R.string.VoiceNoteTranscript__network)
          is VoiceNoteTranscriber.NoSpeech -> failure(R.string.VoiceNoteTranscript__no_speech, retry = false)
          is VoiceNoteTranscriber.Unsupported -> failure(R.string.VoiceNoteTranscript__unsupported, retry = false)
          else -> failure(R.string.VoiceNoteTranscript__failed)
        }
      }
    }
  }

  private fun showProgress(step: TranscriptionProgress) {
    binding.transcriptProgress.isVisible = step is TranscriptionProgress.Downloading
    when (step) {
      is TranscriptionProgress.Downloading -> {
        binding.transcriptProgress.progress = step.percent
        binding.transcriptDetails.text = downloadText.downloading(step)
      }
      is TranscriptionProgress.Detecting -> binding.transcriptDetails.text = context.getString(R.string.VoiceNoteTranscript__detecting, step.percent)
      is TranscriptionProgress.Transcribing -> binding.transcriptDetails.text = context.getString(R.string.VoiceNoteTranscript__progress, step.percent)
    }
  }

  private fun disclose(expanded: Boolean) {
    val state = if (expanded) R.string.VoiceNoteTranscript__expanded else R.string.VoiceNoteTranscript__collapsed
    val icon = if (expanded) R.drawable.symbol_chevron_up_24 else R.drawable.symbol_chevron_down_24
    binding.transcriptDisclosure.isVisible = expanded
    binding.transcriptPrivacy.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, icon, 0)
    ViewCompat.setStateDescription(binding.transcriptPrivacy, context.getString(state))
  }

  private fun prompt(source: VoiceNote, request: VoiceNoteTranscriber.NeedsDownload) {
    binding.transcriptProgress.isVisible = false
    binding.transcriptDetails.text = downloadText.consent(request)
    binding.transcriptPrivacy.isVisible = true
    disclose(false)
    binding.transcriptCancel.isVisible = true
    binding.transcriptAction.setText(R.string.TransferControlView__download)
    binding.transcriptAction.setOnClickListener { start(source, request.models) }
  }

  private fun failure(message: Int, retry: Boolean = true) {
    binding.transcriptProgress.isVisible = false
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
