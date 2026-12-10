package com.amit.emopal.data.media

import android.content.Context
import android.util.Log
import com.amit.emopal.BuildConfig
import com.amit.emopal.data.ai.GeminiClient
import com.amit.emopal.data.ai.LiveVoiceSession
import com.amit.emopal.data.ai.VoiceSink
import com.amit.emopal.domain.model.DriverLanguage
import com.amit.emopal.domain.service.FillerCategory
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The fixed lines EMO records once in its own voice. Keys: [FillerCategory] names plus "CAP". */
object FillerCopy {
    const val CAP = "CAP"

    val lines: Map<Pair<String, DriverLanguage>, String> = buildMap {
        fun row(key: String, hindi: String, hinglish: String, english: String) {
            put(key to DriverLanguage.HINDI, hindi)
            put(key to DriverLanguage.HINGLISH, hinglish)
            put(key to DriverLanguage.ENGLISH, english)
        }
        row("GENERIC", "ठीक है…", "Theek hai…", "Okay…")
        row("NAVIGATE", "रास्ता देखता हूँ…", "Raasta dekhta hoon…", "Finding the way…")
        row("MUSIC", "चलाता हूँ!", "Chalaata hoon!", "On it!")
        row("SEARCH", "एक सेकंड, देखता हूँ…", "Ek second, dekhta hoon…", "One sec, checking…")
        row("PHOTO", "रेडी हो जाइए…", "Ready ho jaiye…", "Get ready…")
        row("PHONE", "अभी करता हूँ…", "Abhi karta hoon…", "Doing it now…")
        row(
            CAP,
            "आज की बातचीत की सीमा पूरी हो गई। गाना, रास्ता और नींद की निगरानी अब भी चालू है।",
            "Aaj ki baaton ki limit poori ho gayi. Gaana, raasta aur neend ki nigrani ab bhi chalu hai.",
            "That's today's chat limit. Music, directions and the sleepiness watch still work."
        )
    }
}

/** Said on the phone's voice when a safety warning has no model and no line of its own (monthly limit). */
object CareLine {
    fun forLanguage(language: DriverLanguage): String = when (language) {
        DriverLanguage.ENGLISH -> "Please drive carefully, I'm right here."
        DriverLanguage.HINGLISH -> "Dhyaan se chalana, main yahin hoon."
        DriverLanguage.HINDI -> "ध्यान से चलाइए, मैं यहीं हूँ।"
    }
}

/** Turns one line of text into EMO's spoken PCM. Opened per recording run, closed after it. */
interface ClipRecorder : AutoCloseable {
    /** Raw PCM of [text] spoken, or null if nothing came back. */
    suspend fun record(text: String): ByteArray?
}

/** [VoiceSink] that keeps what it is given instead of playing it. */
internal class CapturingVoiceSink : VoiceSink {
    private val buffer = ByteArrayOutputStream()

    @Synchronized override fun write(pcm: ByteArray) = buffer.write(pcm, 0, pcm.size)

    override suspend fun drain() = Unit

    override fun stopNow() = Unit

    override fun release() = Unit

    /** Everything written since the last call. */
    @Synchronized fun take(): ByteArray = buffer.toByteArray().also { buffer.reset() }
}

/** Production recorder: one reader Live session, same voice as the persona, audio captured. */
internal class LiveClipRecorder private constructor(
    private val session: LiveVoiceSession,
    private val sink: CapturingVoiceSink
) : ClipRecorder {
    override suspend fun record(text: String): ByteArray? {
        sink.take()
        session.say(text) { error("the reader has no tools") }
        return sink.take().takeIf { it.isNotEmpty() }
    }

    override fun close() = session.close()

    companion object {
        suspend fun open(gemini: GeminiClient): LiveClipRecorder {
            val sink = CapturingVoiceSink()
            return LiveClipRecorder(LiveVoiceSession.openReader(gemini, sink), sink)
        }
    }
}

/**
 * Pre-recorded clips: a short filler played instantly while a slower model thinks, and the
 * daily-cap message. Stored as raw PCM, 16-bit signed little-endian mono at 24 kHz (what Live
 * returns), in `<dir>/<LANG>_<KEY>.pcm`; play it through the same path as Live audio.
 *
 * [ensureRecorded] records whatever is missing (needs network) and re-records everything when
 * the voice changed since the clips were made (`voice.txt`). A recording under 0.3 s, or over 6 s
 * (15 s for the two-sentence cap message), is treated as failed. Lookups never throw and return
 * null for a clip not recorded yet.
 */
@Singleton
class FillerLibrary(
    private val dir: File,
    private val voice: () -> String,
    private val openRecorder: suspend () -> ClipRecorder
) {
    @Inject constructor(
        @ApplicationContext context: Context,
        gemini: GeminiClient
    ) : this(
        File(context.filesDir, "fillers"),
        { BuildConfig.GEMINI_LIVE_VOICE.ifBlank { "Puck" } },
        { LiveClipRecorder.open(gemini) }
    )

    private val mutex = Mutex()

    fun filler(category: FillerCategory, language: DriverLanguage): ByteArray? = read(category.name, language)

    fun capReached(language: DriverLanguage): ByteArray? = read(FillerCopy.CAP, language)

    /** True when every clip exists (for the current voice). */
    fun isComplete(): Boolean = FillerCopy.lines.keys.all { file(it.first, it.second).isFile }

    /**
     * Records the missing clips; a line that fails is skipped and retried next time. Safe to
     * call repeatedly and concurrently; does nothing (and opens no session) when complete.
     */
    suspend fun ensureRecorded() = mutex.withLock {
        val voiceFile = File(dir, VOICE_FILE)
        if (voiceFile.isFile && voiceFile.readText() != voice()) {
            dir.listFiles { f -> f.extension == "pcm" }?.forEach { it.delete() }
        }
        val missing = FillerCopy.lines.filterKeys { (key, language) -> !file(key, language).isFile }
        if (missing.isEmpty()) return@withLock
        dir.mkdirs()
        voiceFile.writeText(voice())
        val recorder = try {
            openRecorder()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not open the recorder", e)
            return@withLock
        }
        try {
            for ((id, text) in missing) {
                val pcm = try {
                    recorder.record(text)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The session is unusable after a network error; the rest wait for next time.
                    Log.w(TAG, "recording ${id.first}/${id.second} failed", e)
                    break
                }
                val maxBytes = if (id.first == FillerCopy.CAP) MAX_CAP_CLIP_BYTES else MAX_CLIP_BYTES
                if (pcm == null || pcm.size !in MIN_CLIP_BYTES..maxBytes) {
                    // Nothing, a clipped stub or a runaway reading: a failed line, retried next time.
                    Log.w(TAG, "recording ${id.first}/${id.second} unusable: ${pcm?.size ?: 0} bytes")
                    continue
                }
                val target = file(id.first, id.second)
                val tmp = File(dir, target.name + ".tmp")
                tmp.writeBytes(pcm)
                if (!tmp.renameTo(target)) tmp.delete()
            }
        } finally {
            recorder.close()
        }
    }

    private fun read(key: String, language: DriverLanguage): ByteArray? =
        runCatching { file(key, language).takeIf { it.isFile }?.readBytes() }.getOrNull()

    private fun file(key: String, language: DriverLanguage) = File(dir, "${language.name}_$key.pcm")

    private companion object {
        const val TAG = "FillerLibrary"
        const val VOICE_FILE = "voice.txt"
        /** 24 kHz, 16-bit mono. */
        const val BYTES_PER_SECOND = 24_000 * 2
        /** A usable filler is 0.3 s to 6 s long. */
        const val MIN_CLIP_BYTES = BYTES_PER_SECOND * 3 / 10
        const val MAX_CLIP_BYTES = BYTES_PER_SECOND * 6
        /** The cap message is two sentences (the Hindi one runs past 6 s read at a normal pace). */
        const val MAX_CAP_CLIP_BYTES = BYTES_PER_SECOND * 15
    }
}
