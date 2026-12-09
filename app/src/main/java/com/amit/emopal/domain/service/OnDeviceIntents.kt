package com.amit.emopal.domain.service

import com.amit.emopal.domain.command.PetCommand

/** Which canned filler line to speak while a command turn is processed. */
enum class FillerCategory { GENERIC, NAVIGATE, MUSIC, SEARCH, PHOTO, PHONE }

sealed interface TurnKind {
    /** A request for an action or lookup: handled by the cheap command model, with a filler line. */
    data class Command(val category: FillerCategory) : TurnKind

    /** Everything else: conversation. */
    data object Chat : TurnKind
}

/**
 * Decides on-device, from a speech transcript, what a turn is.
 *
 * [shortcut] covers safety and basic commands the phone handles itself (free, every plan, after the cap).
 * It errs toward NOT firing: a miss still reaches the model, a wrong mute/watch is worse.
 * [classify] only routes a turn the shortcuts did not take.
 *
 * Keyword sets below are data; this is the file to tune. Entries are matched on whole words after
 * normalisation (lowercase, punctuation and nukta stripped, chandrabindu folded into anusvara), so write
 * them in that form. Multi-word entries match as consecutive words.
 */
object OnDeviceIntents {

    // ---- Shortcut guards -------------------------------------------------------------------

    private const val MAX_SHORTCUT_WORDS = 10
    private const val NEGATION_WINDOW = 3
    /** How close a negation must sit to the sleep word to deny it, for [sleepyAtCap]. */
    private const val DIRECT_NEGATION_WINDOW = 2

    private val conjunctions = setOf("और", "aur", "and", "phir", "फिर")
    private val negations = setOf("नहीं", "नही", "nahi", "nahin", "not", "no", "dont", "don", "never", "मत", "mat")

    // ---- Sleepiness (safety) ---------------------------------------------------------------

    private const val WATCH_MINUTES = 15

    /** Nouns that mean sleepiness when paired with a "coming/feeling" verb. */
    private val sleepNouns = setOf("नींद", "नीद", "neend", "nind", "need")
    private val sleepVerbs = setOf(
        "आ", "आती", "आया", "आई", "लग", "लगी", "लगता", "लगती",
        "aa", "aati", "aaya", "aayi", "lag", "lagi", "lagta", "lagti",
    )

    /** Words that mean sleepiness on their own. */
    private val sleepyWords = setOf("sleepy", "drowsy", "ऊंघ", "ऊंघना", "ऊंघने", "unghna", "oongh", "oonghna")

    /** "Eyes are closing" phrases. */
    private val sleepyPhrases = listOf(
        listOf("आंख", "लग"), listOf("aankh", "lag"), listOf("ankh", "lag"),
        listOf("आंखें", "बंद"), listOf("aankhen", "band", "ho"),
    )

    // ---- Mute (safety) ---------------------------------------------------------------------

    private const val MUTE_MINUTES = 10

    private val mutePhrases = listOf(
        listOf("चुप", "हो", "जाओ"), listOf("चुप", "रहो"), listOf("चुप", "करो"), listOf("चुप", "हो", "जा"),
        listOf("chup", "ho", "jao"), listOf("chup", "raho"), listOf("chup", "karo"), listOf("chup", "ho", "ja"),
        listOf("shant", "ho", "jao"), listOf("शांत", "हो", "जाओ"),
        listOf("बातें", "मत", "सुन"), listOf("बातें", "मत", "सुनो"), listOf("बातें", "मत", "सुनिए"),
        listOf("baatein", "mat", "suno"), listOf("baatein", "mat", "suniye"), listOf("baatein", "mat", "sun"),
        listOf("mute", "kar"), listOf("mute", "ho"), listOf("be", "quiet"), listOf("shut", "up"),
    )

    // ---- Speed -----------------------------------------------------------------------------

    private val speedWords = setOf("raftaar", "raftar", "रफ्तार", "speed", "स्पीड")
    /** A measurement ask: "how much", or "tell me". Generic "can you"/"what"/"how" are deliberately not here. */
    private val speedAsks = setOf(
        "kitni", "kitna", "कितनी", "कितना", "bata", "batao", "bataiye", "बता", "बताओ", "बताइए", "बताना",
    )
    private val speedAskPhrases = listOf(
        listOf("what", "is", "the", "speed"), listOf("what", "is", "my", "speed"), listOf("what", "is", "our", "speed"),
        listOf("whats", "my", "speed"), listOf("whats", "our", "speed"), listOf("whats", "the", "speed"),
    )

    /** Speed talk that is about changing or limiting speed, not reading it out. */
    private val speedChangeWords = setOf("kam", "कम", "limit", "लिमिट", "increase", "decrease", "reduce", "slow", "fast", "faster")
    private val speedChangePrefixes = listOf("badh", "बढ", "ghat", "घट")

    // ---- Pause media -----------------------------------------------------------------------

    private val pauseWords = setOf("pause", "पॉज")
    private val pausePhrases = listOf(
        listOf("gaana", "band"), listOf("gana", "band"), listOf("गाना", "बंद"), listOf("गाने", "बंद"),
        listOf("music", "band"), listOf("stop", "the", "music"), listOf("stop", "music"),
    )

    // ---- Navigate to a saved place ---------------------------------------------------------

    private val navigatePhrases = listOf(
        listOf("le", "chalo"), listOf("le", "chal"), listOf("le", "jao"), listOf("ले", "चलो"), listOf("ले", "चल"),
        listOf("ले", "जाओ"),
        listOf("navigate"), listOf("take", "me"),
    )

    // ---- Turn classification ---------------------------------------------------------------

    private val photoKeywords = listOf(
        "photo", "फोटो", "फ़ोटो", "selfie", "सेल्फी", "picture", "pic", "tasveer", "तस्वीर", "camera", "कैमरा",
        "record", "रिकॉर्ड",
    )
    private val phoneKeywords = listOf(
        "call", "कॉल", "phone", "फोन", "message", "मैसेज", "msg", "sms", "whatsapp", "व्हाट्सएप", "व्हाट्सऐप", "bhejo", "भेजो",
    )
    private val musicKeywords = listOf(
        "play", "bajao", "baja", "bajana", "बजाओ", "बजा", "बजाना", "gaana", "gana", "gaane", "गाना", "गाने", "song", "songs",
        "music", "म्यूजिक", "video", "वीडियो", "playlist", "next", "agla", "अगला",
    )
    private val navigateKeywords = listOf(
        "किलोमीटर", "kilometer", "kilometre", "km", "distance", "दूरी", "रास्ता", "raasta", "rasta", "route",
        "navigate", "directions", "नेविगेट", "petrol", "पेट्रोल", "restaurant", "रेस्टोरेंट", "nearby", "nearest",
        "ले चलो", "le chalo", "kitni door", "कितनी दूर", "kitne door", "कितने दूर", "सबसे पास", "sabse paas",
    )
    private val searchKeywords = listOf(
        "search", "google", "सर्च", "news", "न्यूज़", "न्यूज", "खबर", "समाचार", "market", "मार्केट", "crypto", "क्रिप्टो",
        "price", "प्राइस", "रेट", "भाव", "weather", "मौसम", "score", "स्कोर", "match", "मैच", "पता करो", "pata karo", "dhundo", "ढूंढो",
    )
    private val genericCommandKeywords = listOf(
        "reminder", "रिमाइंडर", "alarm", "अलार्म", "timer", "टाइमर", "याद दिला", "yaad dila", "yaad rakh", "याद रख",
        "volume", "वॉल्यूम", "brightness", "ब्राइटनेस",
    )

    // ---- Public API ------------------------------------------------------------------------

    fun shortcut(text: String, knownPlaces: List<String>): PetCommand? {
        val words = normalise(text)
        if (words.isEmpty() || words.size > MAX_SHORTCUT_WORDS) return null
        if (words.any { it in conjunctions }) return null

        if (isMute(words)) return PetCommand.Mute(MUTE_MINUTES)
        if (isSleepy(words)) return PetCommand.WatchMe(WATCH_MINUTES)
        if (isSpeedQuestion(words)) return PetCommand.CurrentSpeed
        if (isPause(words)) return PetCommand.PauseMedia
        return navigateShortcut(words, knownPlaces)
    }

    /**
     * Sleepiness without the shortcut guards: any length, conjunctions allowed, only a negation of
     * the sleep word itself counts ("neend nahi aa rahi", "not sleepy"), not one elsewhere in the
     * sentence ("nahi nahi, neend aa rahi"). For past the daily cap, where a miss means the cap
     * clip instead of the watch: there, starting a watch wrongly is the cheaper mistake.
     */
    fun sleepyAtCap(text: String): PetCommand? {
        val words = normalise(text)
        val hasVerb = words.any { it in sleepVerbs }
        val sleepy = words.indices.any { i ->
            val w = words[i]
            when {
                // Hindi puts the negation after the noun: "neend (bilkul) nahi aa rahi".
                w in sleepNouns && hasVerb -> !negatedWithin(words, i + 1..i + DIRECT_NEGATION_WINDOW)
                // English before the adjective: "not (very) sleepy".
                w in sleepyWords -> !negatedWithin(words, i - DIRECT_NEGATION_WINDOW until i)
                else -> false
            }
        } || sleepyPhrases.any { p ->
            val at = words.indexOfPhrase(p)
            at >= 0 && !negatedWithin(words, at + 1..at + p.size + 1)
        }
        return if (sleepy) PetCommand.WatchMe(WATCH_MINUTES) else null
    }

    fun classify(text: String): TurnKind {
        val words = normalise(text)
        val category = when {
            photoKeywords.any { words.hasWord(it) } -> FillerCategory.PHOTO
            phoneKeywords.any { words.hasWord(it) } -> FillerCategory.PHONE
            musicKeywords.any { words.hasWord(it) } -> FillerCategory.MUSIC
            navigateKeywords.any { words.hasWord(it) } -> FillerCategory.NAVIGATE
            searchKeywords.any { words.hasWord(it) } -> FillerCategory.SEARCH
            genericCommandKeywords.any { words.hasWord(it) } -> FillerCategory.GENERIC
            else -> return TurnKind.Chat
        }
        return TurnKind.Command(category)
    }

    // ---- Matching --------------------------------------------------------------------------

    private fun isMute(words: List<String>) = mutePhrases.any { words.indexOfPhrase(it) >= 0 }

    private fun isSleepy(words: List<String>): Boolean {
        val anchors = buildList {
            val hasVerb = words.any { it in sleepVerbs }
            if (hasVerb) words.forEachIndexed { i, w -> if (w in sleepNouns) add(i) }
            words.forEachIndexed { i, w -> if (w in sleepyWords) add(i) }
            sleepyPhrases.forEach { p -> words.indexOfPhrase(p).takeIf { it >= 0 }?.let { add(it) } }
        }
        return anchors.any { anchor -> !negatedNear(words, anchor) }
    }

    private fun negatedNear(words: List<String>, anchor: Int): Boolean {
        val from = maxOf(0, anchor - NEGATION_WINDOW)
        val to = minOf(words.lastIndex, anchor + NEGATION_WINDOW)
        return (from..to).any { words[it] in negations }
    }

    private fun negatedWithin(words: List<String>, range: IntRange): Boolean =
        range.any { it in words.indices && words[it] in negations }

    private fun isSpeedQuestion(words: List<String>) =
        words.any { it in speedWords } &&
            (words.any { it in speedAsks } || speedAskPhrases.any { words.indexOfPhrase(it) >= 0 }) &&
            words.none { it in negations || it in speedChangeWords || speedChangePrefixes.any { p -> it.startsWith(p) } }

    private fun isPause(words: List<String>) =
        words.none { it in negations } &&
            (words.any { it in pauseWords } || pausePhrases.any { words.indexOfPhrase(it) >= 0 })

    private fun navigateShortcut(words: List<String>, knownPlaces: List<String>): PetCommand? {
        if (words.any { it in negations }) return null
        if (navigatePhrases.none { words.indexOfPhrase(it) >= 0 }) return null
        val matches = knownPlaces.filter { place ->
            val p = normalise(place)
            p.isNotEmpty() && words.indexOfPhrase(p) >= 0
        }.distinctBy { normalise(it) }
        // Two places mentioned ("ghar se office") is ambiguous about which is the destination: leave to the model.
        return matches.singleOrNull()?.let { PetCommand.NavigateTo(it) }
    }

    private fun List<String>.hasWord(keyword: String): Boolean = indexOfPhrase(normalise(keyword)) >= 0

    private fun List<String>.indexOfPhrase(phrase: List<String>): Int {
        if (phrase.isEmpty() || phrase.size > size) return -1
        for (i in 0..size - phrase.size) {
            if (phrase.indices.all { this[i + it] == phrase[it] }) return i
        }
        return -1
    }

    /**
     * Lowercase Latin, drop nukta, fold chandrabindu to anusvara, drop apostrophes, turn every other
     * non letter/digit/combining-mark character (punctuation, danda, hyphen) into a word break.
     */
    private fun normalise(text: String): List<String> {
        val sb = StringBuilder(text.length)
        for (ch in text.lowercase()) {
            when {
                ch == '़' || ch == '\'' || ch == '’' -> Unit
                ch == 'ँ' -> sb.append('ं')
                Character.isLetterOrDigit(ch) || isMark(ch) -> sb.append(ch)
                else -> sb.append(' ')
            }
        }
        return sb.toString().split(' ').filter { it.isNotEmpty() }
    }

    private fun isMark(ch: Char): Boolean = when (Character.getType(ch).toByte()) {
        Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK -> true
        else -> false
    }
}
