package com.amit.emopal.data

import com.amit.emopal.data.media.ClipRecorder
import com.amit.emopal.data.media.FillerCopy
import com.amit.emopal.data.media.FillerLibrary
import com.amit.emopal.domain.model.DriverLanguage
import com.amit.emopal.domain.model.DriverLanguage.ENGLISH
import com.amit.emopal.domain.model.DriverLanguage.HINDI
import com.amit.emopal.domain.model.DriverLanguage.HINGLISH
import com.amit.emopal.domain.service.FillerCategory
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FillerLibraryTest {
    private val dir: File = Files.createTempDirectory("fillers").toFile()
    private var voice = "Puck"
    private val recorded = mutableListOf<String>()
    private var opened = 0
    private var closed = 0
    private var failOn: String? = null

    private val recorder = object : ClipRecorder {
        override suspend fun record(text: String): ByteArray? {
            recorded += text
            return if (text == failOn) null else text.toByteArray()
        }
        override fun close() { closed++ }
    }

    private fun library() = FillerLibrary(dir, { voice }, { opened++; recorder })

    @After fun cleanup() { dir.deleteRecursively() }

    @Test fun copyHasAll21LinesFromTheTable() {
        assertEquals(21, FillerCopy.lines.size)
        assertEquals("चलाता हूँ!", FillerCopy.lines["MUSIC" to HINDI])
        assertEquals("Raasta dekhta hoon…", FillerCopy.lines["NAVIGATE" to HINGLISH])
        assertEquals("One sec, checking…", FillerCopy.lines["SEARCH" to ENGLISH])
        assertEquals("That's today's chat limit. Music, directions and the sleepiness watch still work.", FillerCopy.lines["CAP" to ENGLISH])
        assertEquals("आज की बातचीत की सीमा पूरी हो गई। गाना, रास्ता और नींद की निगरानी अब भी चालू है।", FillerCopy.lines["CAP" to HINDI])
        for (c in FillerCategory.values()) for (l in DriverLanguage.values()) assertTrue("$c $l", (c.name to l) in FillerCopy.lines)
        for (l in DriverLanguage.values()) assertTrue(("CAP" to l) in FillerCopy.lines)
    }

    @Test fun fillerReturnsFileBytesOrNull() {
        val lib = library()
        assertNull(lib.filler(FillerCategory.MUSIC, HINDI))
        File(dir, "HINDI_MUSIC.pcm").apply { parentFile.mkdirs() }.writeBytes(byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), lib.filler(FillerCategory.MUSIC, HINDI))
        assertNull(lib.filler(FillerCategory.MUSIC, ENGLISH))
        assertNull(lib.capReached(HINDI))
    }

    @Test fun ensureRecordedWritesOnlyMissingFiles() = runBlocking {
        dir.mkdirs()
        val existing = File(dir, "HINDI_MUSIC.pcm").apply { writeBytes(byteArrayOf(9)) }
        File(dir, "voice.txt").writeText("Puck")
        val lib = library()
        lib.ensureRecorded()
        assertEquals(20, recorded.size)
        assertFalse(FillerCopy.lines["MUSIC" to HINDI]!! in recorded)
        assertArrayEquals(byteArrayOf(9), existing.readBytes())
        assertArrayEquals("That's today's chat limit. Music, directions and the sleepiness watch still work.".toByteArray(), lib.capReached(ENGLISH))
        assertEquals(1, closed)
        recorded.clear()
        lib.ensureRecorded()
        assertEquals(1, opened)
        assertEquals(0, recorded.size)
    }

    @Test fun failedLineLeavesNoFileAndIsRetriedNextTime() = runBlocking {
        failOn = FillerCopy.lines["GENERIC" to ENGLISH]
        val lib = library()
        lib.ensureRecorded()
        assertNull(lib.filler(FillerCategory.GENERIC, ENGLISH))
        assertTrue(lib.filler(FillerCategory.MUSIC, ENGLISH) != null)
        failOn = null
        recorded.clear()
        lib.ensureRecorded()
        assertEquals(listOf("Okay…"), recorded)
    }

    @Test fun voiceChangeDeletesAndReRecords() = runBlocking {
        val lib = library()
        lib.ensureRecorded()
        assertEquals("Puck", File(dir, "voice.txt").readText())
        voice = "Kore"
        recorded.clear()
        lib.ensureRecorded()
        assertEquals(21, recorded.size)
        assertEquals("Kore", File(dir, "voice.txt").readText())
    }
}
