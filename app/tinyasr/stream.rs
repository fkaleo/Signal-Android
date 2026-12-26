// SPDX-License-Identifier: GPL-3.0-or-later
// Compiled inside TinyASR's C API. All objects are confined to a single decode.
use super::{bytes, put, samples, CFile};
use crate::{lid, vad::CHUNK, Vad, VadState, SAMPLE_RATE};
use std::ffi::c_char;
use std::ptr::{null, null_mut};

const RATE: usize = SAMPLE_RATE as usize;
const MAX: usize = 30 * RATE; // TinyLID's entire input window
const PAD: usize = RATE / 5;
const MIN_SPEECH: usize = RATE / 4;
const MIN_SILENCE: usize = RATE / 10;

/// Incremental equivalent of lid::Model::speech_ranges, including padding, short
/// gaps and overlapping ranges. Never keep a whole turn waiting for a pause.
struct Detector {
    model: lid::Model,
    vad: Vad,
    state: VadState,
    recent: Vec<f32>,
    speech: Vec<f32>,
    base: usize,
    at: usize,
    start: Option<usize>,
    quiet: Option<usize>,
    next: usize,
    through: usize,
    out: Vec<u8>,
}

impl Detector {
    fn new(model: &[u8], vad: &[u8]) -> Result<Self, &'static str> {
        Ok(Self {
            model: lid::Model::from_bytes(model)?,
            vad: Vad::from_onnx(vad)?,
            state: VadState::new(),
            recent: Vec::new(),
            speech: Vec::with_capacity(MAX),
            base: 0,
            at: 0,
            start: None,
            quiet: None,
            next: 0,
            through: 0,
            out: Vec::new(),
        })
    }

    fn collect(&mut self, until: usize) {
        let end = self.through.min(until);
        if end > self.next {
            let count = (end - self.next).min(MAX - self.speech.len());
            let i = self.next - self.base;
            self.speech.extend_from_slice(&self.recent[i..i + count]);
            self.next += count;
        }
    }

    fn push(&mut self, pcm: &[f32], last: bool) {
        self.recent.extend_from_slice(pcm);
        let end = self.base + self.recent.len();
        while self.at + CHUNK <= end && self.speech.len() < MAX {
            let i = self.at - self.base;
            let p = self.vad.chunk(&mut self.state, &self.recent[i..i + CHUNK]);
            if self.start.is_none() && p > 0.5 {
                self.start = Some(self.at);
            }
            self.at += CHUNK;
            if let Some(start) = self.start {
                if p > 0.35 {
                    self.quiet = None;
                } else if self.at - *self.quiet.get_or_insert(self.at - CHUNK) >= MIN_SILENCE {
                    self.start = None;
                }
                let voiced_end = self.quiet.unwrap_or(self.at);
                if voiced_end - start >= MIN_SPEECH {
                    self.next = self.next.max(start.saturating_sub(PAD));
                    self.through = voiced_end + PAD;
                }
            }
            self.collect(self.at);
        }
        if last {
            self.collect(end);
        }
        // A tentative onset can still qualify after a short pause. Keep its
        // pre-roll, as well as the incomplete VAD chunk, across pushes.
        let keep = PAD + MIN_SPEECH + MIN_SILENCE + CHUNK;
        let drop = self.at.saturating_sub(keep).saturating_sub(self.base);
        self.recent.drain(..drop);
        self.base += drop;
    }
}

// SAFETY: the JNI owner passes direct buffers for the call only, uses a unique
// handle until release and copies each result before the next call.
#[unsafe(no_mangle)]
unsafe extern "C" fn signal_detector_new(model: *const u8, len: usize, vad: *const u8, size: usize) -> *mut Detector {
    let (Some(model), Some(vad)) = (unsafe { bytes(model, len) }, unsafe { bytes(vad, size) }) else {
        return null_mut();
    };
    Detector::new(model, vad).map_or(null_mut(), |d| Box::into_raw(Box::new(d)))
}

#[unsafe(no_mangle)]
unsafe extern "C" fn signal_detector_push(d: *mut Detector, audio: *const f32, n: usize, last: bool) -> *const c_char {
    let Some(d) = (unsafe { d.as_mut() }) else { return null() };
    d.push(unsafe { samples(audio, n) }, last);
    if !last && d.speech.len() < MAX {
        return c"".as_ptr();
    }
    if d.speech.is_empty() {
        return c"nospeech".as_ptr();
    }
    let scores = d.model.predict(&d.speech, lid::Mode::Exact);
    put(&mut d.out, d.model.top(&scores, 1)[0].0)
}

#[unsafe(no_mangle)]
unsafe extern "C" fn signal_detector_free(d: *mut Detector) {
    if !d.is_null() {
        drop(unsafe { Box::from_raw(d) });
    }
}

// Use the file engine's own end-of-turn, punctuation, overlap and join logic.
// Copy only committed text. Partial words are never displayed or concatenated.
#[unsafe(no_mangle)]
unsafe extern "C" fn signal_file_push(f: *mut CFile, audio: *const f32, n: usize, last: bool) -> *const c_char {
    let Some(f) = (unsafe { f.as_mut() }) else { return null() };
    let mut text = String::new();
    for word in f.f.push_pcm(unsafe { samples(audio, n) }, last) {
        if !word.join {
            text.push(' ');
        }
        text.push_str(&word.text);
    }
    put(&mut f.out, &text)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{Files, Models, Transcription, DEFAULT_BEAM};

    // Use caller-supplied public speech and local weights. No network, audio
    // files or models are required by the normal build or the JVM tests.
    #[test]
    #[ignore = "requires the offline fixtures described in the README"]
    fn incremental_file_matches_original() {
        let read = |name| std::fs::read(std::env::var_os(name).unwrap()).unwrap();
        let vad = read("VAD_MODEL");
        let lid = read("LID_MODEL");
        let asr = read("ASR_MODEL");
        let language = std::env::var("ASR_LANGUAGE").unwrap();
        let pcm: Vec<f32> = read("PUBLIC_PCM")
            .chunks_exact(2)
            .map(|b| i16::from_le_bytes([b[0], b[1]]) as f32 / 32768.)
            .collect();
        assert!(!pcm.is_empty());
        let models = Models::load(Files { asr: &asr, vad: &vad }).unwrap();
        let mut detector = lid::Model::from_bytes(&lid).unwrap();
        detector.set_vad(&vad).unwrap();
        let mut audio = vec![0.; 330 * RATE];
        for silent in [audio.len(), audio.len() - pcm.len(), 0] {
            for (i, sample) in audio[silent..].iter_mut().enumerate() {
                *sample = pcm[i % pcm.len()];
            }
            let mut d = Detector::new(&lid, &vad).unwrap();
            let mut stream = Transcription::new(&models, &[], &[&language], DEFAULT_BEAM);
            let mut words = Vec::new();
            for block in audio.chunks(7999) {
                if d.speech.len() < MAX {
                    d.push(block, false);
                }
                words.extend(stream.push_pcm(block, false));
                assert!(stream.duration() < 60.);
            }
            d.push(&[], true);
            words.extend(stream.push_pcm(&[], true));
            let mut speech = detector.speech(&audio).unwrap();
            speech.truncate(MAX);
            assert!(d.speech == speech);
            let reference = Transcription::new(&models, &audio, &[&language], DEFAULT_BEAM).flatten();
            let key = |w: crate::Word| (w.text, w.join);
            assert!(words.into_iter().map(key).eq(reference.map(key)));
        }
    }
}
