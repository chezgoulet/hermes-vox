package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pins the Supertonic 3 bundle row to the verified k2-fsa tts-models release artifact. */
class ModelCatalogSupertonicTest {

    private val spec = ModelCatalog.blessed.first { it.id == "supertonic" }

    @Test fun the_row_names_the_verified_supertonic_3_archive() {
        assertEquals("sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2", spec.file)
        assertEquals(128.8, spec.sizeMB, 1e-9)
        assertEquals(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/" +
                "sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2",
            spec.url)
        assertEquals("82fa96f91c4ef8abaae3a14a3f4153facf88bed821d1f7331cec2700f432c427", spec.sha256)
    }

    @Test fun the_required_files_are_the_engine_files_inside_the_archive() {
        assertEquals(listOf(
            "duration_predictor.int8.onnx",
            "text_encoder.int8.onnx",
            "vector_estimator.int8.onnx",
            "vocoder.int8.onnx",
            "tts.json",
            "unicode_indexer.bin",
            "voice.bin",
        ), ModelCatalog.SUPERTONIC_FILES)
    }
}
