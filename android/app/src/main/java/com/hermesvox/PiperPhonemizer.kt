package com.hermesvox

/**
 * Piper's espeak-ng phonemizer, the GPL-3.0 companion to the Apache-2.0
 * sherpa-onnx 2.x runtime.
 *
 * sherpa-onnx 2.0.4 still runs Piper's VITS model, but it no longer links
 * espeak-ng; it takes pre-phonemized Unicode codepoints in
 * `GenerationConfig.phonemeCodepoints`. This wrapper calls the pinned
 * espeak-ng/piper-phonemize native library beside it and returns those
 * codepoints, one array per sentence.
 *
 * Native library built by `scripts/build-piper-phonemize.sh`; the espeak-ng
 * data directory ships inside each Piper model archive.
 */
internal object PiperPhonemizer {

    private var loaded: Boolean = false

    private fun load(): Boolean {
        if (loaded) return true
        return try {
            System.loadLibrary("piper_phonemize")
            loaded = true
            true
        } catch (_: Throwable) {
            false
        }
    }

    private external fun nativeInit(dataDir: String): Boolean
    private external fun nativePhonemize(text: String, voice: String): Array<String>?

    /** Initialise espeak-ng with [dataDir] (the model's `espeak-ng-data`). Idempotent. */
    fun init(dataDir: String): Boolean = load() && try { nativeInit(dataDir) } catch (_: Throwable) { false }

    /**
     * Phonemize [text] for [voice] (an espeak voice name such as `en-us` or `fr`)
     * into sentences of Unicode codepoints. Null when the native engine cannot run.
     */
    fun phonemize(text: String, voice: String): Array<IntArray>? {
        if (!load()) return null
        val sentences = try { nativePhonemize(text, voice) } catch (_: Throwable) { null } ?: return null
        return toCodepoints(sentences)
    }

    /** Pure conversion so the sentence → codepoint shape is unit-testable off-device. */
    internal fun toCodepoints(sentences: Array<String>): Array<IntArray>? {
        val out = sentences.map { it.codePoints().toArray() }.filter { it.isNotEmpty() }
        return if (out.isEmpty()) null else out.toTypedArray()
    }
}
