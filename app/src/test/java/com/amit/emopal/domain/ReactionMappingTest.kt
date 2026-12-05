package com.amit.emopal.domain

import com.amit.emopal.domain.model.Reaction
import com.amit.emopal.domain.model.poseFrames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReactionMappingTest {

    @Test
    fun `cry words get tears, sad words don't`() {
        for (w in listOf("cry", "crying", "tears", "weep", "sob", "aansu", "rona")) {
            assertEquals(w, Reaction.CRY, Reaction.forExpression(w))
        }
        assertEquals(Reaction.SAD, Reaction.forExpression("sad"))
        assertEquals(Reaction.SAD, Reaction.forExpression("upset"))
    }

    @Test
    fun `only the cry pose sheds tears`() {
        assertTrue(Reaction.CRY.poseFrames().any { it.tears > 0.9f })
        Reaction.entries.filter { it != Reaction.CRY }.forEach { r ->
            assertTrue(r.name, r.poseFrames().all { it.tears == 0f })
        }
    }
}
