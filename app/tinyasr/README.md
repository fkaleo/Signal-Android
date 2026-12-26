# Voice note transcription experiment

The opt-in build targets arm64 Android and the production Signal service. Its
launcher label is **Signal Voice Test** and its package is
`org.thoughtcrime.securesms.voicenotes`. Use a separate test number and only
nonprivate messages. Registering your existing Signal number can deregister
your primary device. Do not restore or transfer your message history.
This is a debuggable build. Registration, CAPTCHA routing and push notifications
may be affected by the different app ID and signing certificate. This build omits
the Android account authenticator and contact sync adapter that use Signal's
official account type. Leave contacts access off and use a test conversation.

## Build

Use JDK 21, the project SDK (platform 37.0, build tools 36.0.0), NDK
28.0.13004108 and a Rust toolchain with the aarch64-linux-android target.
Set ANDROID_HOME and JAVA_HOME first. The build uses Bash, curl, tar, patch and shasum.

```sh
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.0.13004108"
export RUSTUP_TOOLCHAIN=nightly-2026-09-24
./gradlew -PlocalVoiceNotes :Signal-Android:assemblePlayProdDebug
```

The property limits the build to playProdDebug. Without it there is no
transcribe action, native dependency or change of package. Check the final
APK with aapt and apksigner before installing. Keep the APK and debug key
private. Run instrumentation separately since Signal changes the application
ID and test configuration when AndroidTest tasks are requested.

## Try it

In an accepted conversation, tap **Transcribe** below a downloaded voice
note. Approve the detector and voice activity files, then the specific
language pack. Downloads disclose the requested file, IP address and timing
to Hugging Face and its CDN. Verified files live in the app cache. Once
cached, repeat in airplane mode. Clearing the app cache removes the models.
Detection can be wrong, especially for very short or multilingual speech.

Inference uses the encrypted attachment reader and Signal’s waveform decoder.
Only one inference runs at a time. The first pass collects up to 30 seconds
of speech with Silero VAD for language identification. The second reopens
the attachment and feeds half-second blocks to the file recognizer. Neither
pass writes decoded audio to disk. The inline result is limited to 262,144
UTF-16 code units to bound text layout. No audio or transcript is sent to
the model host. Text lives in the expanded row and is discarded on collapse,
detach, replacement, deletion or expiry. No message, receipt, sync or backup
fields are added.
The experimental internal V2 media renderer is outside this draft.

TinyASR 0.1.0's live Session retains audio during long stretches of silence.
The [patch](tinyasr-stream.patch) lets its file engine consume incremental
input while keeping the native VAD state, sentence boundaries, overlap and
word joins. It drops committed audio outside the left context and removes
only the middle of long silent runs. Timestamps are relative to the retained
window and are not used. [The adapter](stream.rs) also collects the same
padded speech ranges as TinyLID without storing entire turns.

## Tests

```sh
./gradlew -PlocalVoiceNotes :Signal-Android:testPlayProdDebugUnitTest \
  --tests 'org.thoughtcrime.securesms.audio.transcription.*' \
  --tests 'org.thoughtcrime.securesms.audio.AudioWaveFormGeneratorTest'
```

To compare native streaming with file mode, set `VAD_MODEL`, `LID_MODEL`
and `ASR_MODEL` to the paths of the uncompressed local models. Set
`ASR_LANGUAGE` to a language code in the pack and `PUBLIC_PCM` to a short
public sample in that language (mono, 16 kHz, signed little-endian PCM16).
After building the patched crate, run from the repository root with absolute
fixture paths. The test covers 330 seconds of silence, late speech and
repeated speech across unaligned input boundaries.

```sh
cargo test --offline --locked --release --lib --features c-api \
  --manifest-path app/build/tinyasr/tinyasr-0.1.0/Cargo.toml \
  incremental_file_matches_original -- --ignored
```

For the UI test use a disposable arm64 emulator with no real accounts or
other connected devices. The isolated test harness seeds a local conversation
with two copies of the public whisper.cpp JFK audio sample. The test taps
the real actions, including download consent. It requires network access for
the models. The AAC fixture goes only into the instrumentation APK.

```sh
mkdir -p local/voice-test
curl -fsSL https://raw.githubusercontent.com/ggml-org/whisper.cpp/master/samples/jfk.wav -o local/jfk.wav
echo '59dfb9a4acb36fe2a2affc14bacbee2920ff435cb13cc314a08c13f66ba7860e  local/jfk.wav' | shasum -a 256 -c - &&
ffmpeg -i local/jfk.wav -ar 44100 -ac 1 -c:a aac -b:a 64k -f adts local/voice-test/jfk.aac
./gradlew -PlocalVoiceNotes :Signal-Android:connectedPlayProdDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=org.thoughtcrime.securesms.conversation.v2.VoiceNoteTranscriptTest
```

## Licensing

TinyASR 0.1.0 is built from the checksum-pinned source crate using its C API
and has no other Cargo dependencies. The model card licenses the weights
under GPLv3 or later. Silero VAD is MIT licensed. See the [notices](assets/tinyasr-notices.txt)
and the license copied from the crate. Section 13 of GPLv3 and AGPLv3
permits the combination, with GPLv3 continuing to govern the GPL portions.
Preserve the notices and provide corresponding source, including the native
code and build instructions, for any distribution.
