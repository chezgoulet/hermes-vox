package com.hermesvox

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pins the Supertonic 3 bundle row to the verified k2-fsa tts-models release artifact. */
class ModelCatalogSupertonicTest {

    private val spec = ModelCatalog.blessed.first { it.id == "supertonic" }

    /** The v1.6 bundle that 0.9.1.4 installed into the SAME `models/supertonic` directory. */
    private val v16Sizes = mapOf(
        "duration_predictor.int8.onnx" to 1_521_526L,
        "text_encoder.int8.onnx" to 27_431_318L,
        "vector_estimator.int8.onnx" to 40_686_657L,
        "vocoder.int8.onnx" to 25_977_132L,
        "tts.json" to 8_699L,
        "unicode_indexer.bin" to 262_144L,
        "voice.bin" to 517_168L,
    )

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
        assertEquals("every engine file needs a legacy size", ModelCatalog.SUPERTONIC_FILES,
            ModelCatalog.SUPERTONIC_FILE_SIZES.keys.toList())
    }

    @Test fun an_old_v16_bundle_left_by_an_upgrade_is_not_installed() {
        val dir = Files.createTempDirectory("vox-supertonic-v16").toFile()
        try {
            bundle(dir, v16Sizes)
            // All seven filenames are present, exactly as the old filename-only check saw them.
            assertTrue(ModelCatalog.SUPERTONIC_FILES.all { File(dir, it).isFile })
            assertFalse("v1.6 must not pass as Supertonic 3",
                ModelCatalog.isInstalledIn(dir, "supertonic"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun a_v3_bundle_downloaded_before_stamps_is_still_installed() {
        val dir = Files.createTempDirectory("vox-supertonic-v3").toFile()
        try {
            bundle(dir, ModelCatalog.SUPERTONIC_FILE_SIZES)
            assertTrue("a genuine v3 install must not be forced to download again",
                ModelCatalog.isInstalledIn(dir, "supertonic"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun a_stamped_install_must_match_the_current_pinned_artifact() {
        val dir = Files.createTempDirectory("vox-supertonic-stamp").toFile()
        try {
            for (name in ModelCatalog.SUPERTONIC_FILES) File(dir, name).writeText("x")
            val stamp = File(dir, ModelCatalog.INSTALL_STAMP)
            stamp.writeText(spec.sha256)
            assertTrue(ModelCatalog.isInstalledIn(dir, "supertonic"))
            // The next model bump changes spec.sha256: the old stamp invalidates the dir.
            stamp.writeText("0".repeat(64))
            assertFalse("a stamp for another artifact must not count as installed",
                ModelCatalog.isInstalledIn(dir, "supertonic"))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun bundle(dir: File, sizes: Map<String, Long>) {
        dir.mkdirs()
        for ((name, size) in sizes) {
            RandomAccessFile(File(dir, name), "rw").use { it.setLength(size) }
        }
    }
}
