package com.amit.emopal.data.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FirebaseConfigTest {

    @Test fun `blank app id gives no options`() {
        assertNull(FirebaseBootstrap.options("", "k", "p"))
    }

    @Test fun `blank api key gives no options`() {
        assertNull(FirebaseBootstrap.options("a", "  ", "p"))
    }

    @Test fun `blank project id gives no options`() {
        assertNull(FirebaseBootstrap.options("a", "k", ""))
    }

    @Test fun `all values present builds options`() {
        val options = FirebaseBootstrap.options("a", "k", "p")
        assertNotNull(options)
        assertEquals("p", options!!.projectId)
        assertEquals("a", options.applicationId)
        assertEquals("k", options.apiKey)
    }
}
