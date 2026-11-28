package app.focal.core

/**
 * Every tuning constant of the speech pipeline, in one place.
 *
 * The values come from the host experiments on read speech (FLEURS, 7 languages) and their audit.
 * Constants marked provisional are not validated for natural dictation: re-check them on the owner's
 * recordings before relying on them. Times are milliseconds unless the name says otherwise; PCM is
 * 16 kHz mono 16-bit.
 */
object SpeechTuning {
    const val SAMPLE_RATE = 16_000
    const val SAMPLES_PER_MS = SAMPLE_RATE / 1000

    // Segmenter: a window is cut at the first pause once it holds MIN audio, and hard-cut by MAX.
    const val MIN_WINDOW_MS = 6_000L
    const val MAX_WINDOW_MS = 20_000L
    /** Shorter maximum window on <= 6 GB RAM phones: cuts Conformer attention peak memory and Finish -> ready latency. */
    const val LEAN_MAX_WINDOW_MS = 15_000L
    /** Synthetic pure-silence lead-in prepended to windows with no real left context (2 x 80 ms Conformer frames). */
    const val START_PAD_MS = 160L
    /** A non-speech run this long is a pause; the cut lands half of it into the pause. */
    const val PAUSE_MS = 500L
    /** Hard cuts only: each neighbour reaches half of this across the cut. */
    const val HARD_CUT_OVERLAP_MS = 1_000L
    /** Shortest quiet run that places a hard cut; below it the 5-frame energy minimum does. */
    const val HARD_CUT_MIN_RUN_MS = 60L
    /** Audio decoded after a pause cut; words whose midpoint falls in it belong to the next window. */
    const val RIGHT_CONTEXT_MS = 1_000L
    /** Pure-pause audio decoded before a pause-cut window, without a keep filter. */
    const val PAUSE_LEAD_IN_MS = 250L
    /**
     * After process death the detector is re-warmed on this much audio before the open window (the
     * relative-energy fallback on its whole 10 s history instead).
     */
    const val RECOVERY_WARM_UP_MS = 2_000L

    // Silero VAD (sherpa-onnx v2.0.1 defaults as used in the experiments).
    const val VAD_WINDOW_SAMPLES = 512
    const val VAD_THRESHOLD = 0.5f
    const val VAD_MIN_SPEECH_SAMPLES = 1_600
    const val VAD_MIN_SILENCE_SAMPLES = 800

    // Window gate: windows that are not worth decoding, and results that are not shown.
    /** A window owning less audio than this is recorded as silent without decoding. */
    const val MIN_DECODE_MS = 200L
    /** A window whose peak sample is below this level is recorded as silent without decoding. */
    const val SILENCE_PEAK_DBFS = -60.0
    /** A decode of a window without any detected speech is stored but hidden up to this many words. */
    const val HALLUCINATION_MAX_WORDS = 2

    // Words and window merge.
    const val MIN_WORD_END_MS = 40L
    /** Overlapped seams: the later copy of a repeated word starting this close is dropped. */
    const val DEDUPE_MS = 480L

    // Formatting. The measured pause is next start - previous end from TDT token times, which runs
    // about 0.3-0.5 s longer than the acoustic gap, so these are in "measured pause" units.
    /** Seam repair only acts on seams with a shorter pause than this. */
    const val SEAM_PAUSE_MS = 800L
    // Paragraphs. A week of dictation on a phone read as one block of text with the first thresholds (2.0 s, 3.5 s,
    // 80 words): people speak notes without the long pauses those waited for. These close a paragraph every few
    // sentences; a paragraph of one sentence still needs the long pause.
    /** Provisional: pause after a sentence end that starts a paragraph (with MIN sentences). */
    const val PARAGRAPH_PAUSE_MS = 1_500L
    /** Provisional: pause after a sentence end that always starts a paragraph. */
    const val LONG_PAUSE_MS = 3_000L
    /** A long pause can separate unpunctuated thoughts once the current one has this many words. */
    const val UNPUNCTUATED_MIN_WORDS = 12
    /** Provisional. */
    const val PARAGRAPH_MIN_SENTENCES = 2
    /** Provisional: a paragraph closes at the first sentence end once it holds this many words (some six lines on a phone). */
    const val PARAGRAPH_MAX_WORDS = 48
    /** Minimum natural breath pause required when closing a paragraph solely because it reached [PARAGRAPH_MAX_WORDS]. */
    const val PARAGRAPH_MAX_WORDS_PAUSE_MS = 500L
    /**
     * A paragraph that reaches this many words without closing at a sentence end closes anyway (speech the
     * recognizer did not punctuate), so no paragraph grows without bound.
     */
    const val PARAGRAPH_CAP_WORDS = 2 * PARAGRAPH_MAX_WORDS
    /** ... at the longest pause among its last this many words (ties: the latest, so even pauses cut at the cap). */
    const val PARAGRAPH_CAP_LOOKBACK_WORDS = 40
    /**
     * A derived title is at most this long: two lines of the stage's headline and of a note's title, usually one
     * line of a library row. A longer first sentence is shortened to whole words, without an ellipsis.
     */
    const val TITLE_MAX_CHARS = 36
    /** A first sentence shorter than this is extended by the next one for the title. */
    const val TITLE_MIN_CHARS = 12

    // Doubtful words (provisional GO): min content-token probability below the threshold.
    const val DOUBT_ENABLED = true
    const val DOUBT_THRESHOLD = 0.5
    /** Minimum token confidence for a word in the note to serve as a whole-note spelling suggestion in Review. */
    const val CONFIDENT_SPELLING_THRESHOLD = 0.75

    // Ephemeral live tail preview (in-memory only while recording with app visible; never alters committed windows).
    /** Minimum durable audio in the open window before the first live preview runs while speaking continuously. */
    const val LIVE_PREVIEW_MIN_MS = 2_800L
    /** Shorter minimum audio when the speaker has already paused briefly (complete phrase, cleaner acoustics). */
    const val LIVE_PREVIEW_PAUSE_MIN_MS = 1_800L
    /** Trailing silence duration treated as a brief natural pause for cleaner live preview phrasing. */
    const val LIVE_PREVIEW_PAUSE_MS = 350L
    /** Additional durable audio required before refreshing an open-window live preview while continuously speaking. */
    const val LIVE_PREVIEW_STEP_MS = 2_000L
    /** Additional durable audio required before triggering an early pause-boundary refresh. */
    const val LIVE_PREVIEW_PAUSE_STEP_MS = 600L
    /** Sliding acoustic window decoded for live preview once an open window grows long, avoiding O(N^2) re-decoding. */
    const val LIVE_PREVIEW_TAIL_WINDOW_MS = 7_500L
    /** Leading margin trimmed from a sliding preview crop so words cut mid-syllable at the crop start are ignored. */
    const val LIVE_PREVIEW_CROP_MARGIN_MS = 400L
    /** Minimum wall-clock multiplier over the previous preview decode duration (~25% max worker duty cycle). */
    const val LIVE_PREVIEW_DUTY_MULTIPLIER = 4L
    /** Minimum detected speech in the open window so Parakeet Ultra has enough context for language lock. */
    const val LIVE_PREVIEW_MIN_SPEECH_MS = 1_100L
    /** Shorter minimum detected speech when the speaker has already paused after a short phrase. */
    const val LIVE_PREVIEW_PAUSE_MIN_SPEECH_MS = 650L
    /** While actively speaking, withhold words ending inside this trailing margin so half-spoken words never appear. */
    const val LIVE_PREVIEW_UNSTABLE_TAIL_MS = 450L
    /** Minimum completed content words required before revealing the first non-paused preview. */
    const val LIVE_PREVIEW_MIN_WORDS = 3
    /** Maximum share of low-confidence words allowed on the very first non-paused preview pass. */
    const val LIVE_PREVIEW_INITIAL_DOUBT_RATIO = 0.25
    /** Maximum share of low-confidence words allowed in any live preview before withholding it as noisy. */
    const val LIVE_PREVIEW_MAX_DOUBT_RATIO = 0.50
}
