package com.hermesvox

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** R1.4: every clip name the rotations can return exists in the committed assets. */
class ErClipsTest {

    private val clips = File("src/main/assets/clips")

    @Test fun every_rotation_clip_exists_on_disk() {
        for (kind in listOf("warm", "neutral", "lag", "other")) {
            for (rotate in -6..6) {
                val name = ErClips.clipFor(kind, rotate)
                val file = File(clips, "$name.pcm")
                assertTrue("$kind rotation $rotate -> missing ${file.path}", file.isFile)
                assertTrue("$kind rotation $rotate -> empty ${file.path}", file.length() > 0)
            }
        }
    }

    @Test fun the_warm_rotation_names_no_absent_literals() {
        val warm = (-3..3).map { ErClips.clipFor("warm", it) }.toSet()
        assertFalse("mm_warm is not committed", warm.contains("mm_warm"))
        assertFalse("mhm_warm is not committed", warm.contains("mhm_warm"))
        val source = File("src/main/java/com/hermesvox/ErClips.kt").readText()
        assertFalse(source.contains("mm_warm"))
        assertFalse(source.contains("mhm_warm"))
    }
}
