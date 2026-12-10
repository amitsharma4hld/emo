package com.amit.emopal.domain.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StableIdsTest {
    @Test fun matchesPythonUuid5KnownAnswers() {
        // python3: uuid.uuid5(uuid.UUID("981bc9ee-1358-436e-87ae-bdeceffdaf26"), name)
        assertEquals("de350b84-0b25-5af7-909b-6b742e6defc5", StableIds.uuidFor("pet", "p1"))
        assertEquals("a216d537-a619-5642-a397-e364b6de0a1e", StableIds.uuidFor("person", "amit"))
        assertEquals("7ffb596d-ab54-56a8-bc31-ff99a1e40513", StableIds.uuidFor("memory_fact", "x|y|z|123"))
        assertEquals("fc968d38-b6cb-55db-b259-12511e0dbfbd", StableIds.uuidFor("relationship", "stats"))
    }

    @Test fun uuid5Rfc4122Vector() {
        // RFC 4122 namespace DNS + www.example.com (python uuid.uuid5(NAMESPACE_DNS, ...))
        assertEquals(
            "2ed6657d-e927-568b-95e1-2665a8aea6a2",
            StableIds.uuid5("6ba7b810-9dad-11d1-80b4-00c04fd430c8", "www.example.com"),
        )
    }

    @Test fun shapeIsVersion5Variant1AndDeterministic() {
        val u = StableIds.uuidFor("place", "home")
        assertTrue(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$").matches(u))
        assertEquals(u, StableIds.uuidFor("place", "home"))
        assertNotEquals(u, StableIds.uuidFor("car", "home"))
    }

    @Test fun naturalKeys() {
        assertEquals("amit", StableIds.personKey("  Amit "))
        assertEquals("amit|family|likes tea|99", StableIds.memoryFactKey("Amit", "family", "likes tea", 99))
        assertEquals("achievement:First Drive", StableIds.achievementKey("First Drive"))
    }

    @Test fun cabinMemberKeepsExistingUuid() {
        val u = "de350b84-0b25-5af7-909b-6b742e6defc5"
        assertEquals(u, StableIds.cabinMemberUuid(u))
        assertEquals(StableIds.uuidFor("cabin_member", "7"), StableIds.cabinMemberUuid("7"))
    }
}
