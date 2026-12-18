package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** R1.3: the semantic endpointer keeps its opt-in switch and ships default off. */
class SemanticEndpointTest {

    @Test fun defaults_off_and_keeps_its_opt_in_switch() {
        assertEquals("semantic_endpoint", SemanticEndpoint.KEY)
        assertFalse("semantic endpointing defaults off", SemanticEndpoint.DEFAULT_ON)
    }
}
