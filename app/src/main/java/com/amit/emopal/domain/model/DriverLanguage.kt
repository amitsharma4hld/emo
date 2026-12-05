package com.amit.emopal.domain.model

/**
 * The language EMO's own offline lines (safety warnings through the phone's TTS) should use.
 * Gemini answers in whatever the driver speaks, any Indian language included; these fixed
 * lines can't, so they follow the closest of the three.
 */
enum class DriverLanguage {
    ENGLISH, HINGLISH, HINDI;

    companion object {
        /** Persona default until the driver has said anything. */
        val DEFAULT = HINGLISH

        fun detect(text: String): DriverLanguage? {
            val letters = text.filter { it.isLetter() }
            if (letters.isEmpty()) return null
            val devanagari = letters.count { it in 'ऀ'..'ॿ' }
            if (devanagari * 2 >= letters.length) return HINDI
            val otherScript = letters.count { it.code > 0x24F && it !in 'ऀ'..'ॿ' }
            // Tamil, Bengali, Telugu…: no offline lines in those yet; Hinglish is the closest
            // shared register, and Gemini itself still answers in their language.
            if (otherScript * 2 >= letters.length) return HINGLISH
            val words = text.lowercase().split(Regex("[^a-z]+")).filter { it.isNotEmpty() }
            val hindiWords = words.count { it in HINDI_WORDS }
            return if (hindiWords >= 1 && hindiWords * 5 >= words.size) HINGLISH else ENGLISH
        }

        private val HINDI_WORDS = setOf(
            "hai", "hain", "ho", "hoon", "hu", "kya", "kyu", "kyun", "nahi", "nahin", "mat", "mujhe",
            "mera", "meri", "mere", "tum", "aap", "apna", "karo", "kar", "kardo", "chalo", "chal",
            "bajao", "lagao", "dikhao", "batao", "kuch", "aur", "yaar", "bhai", "acha", "accha",
            "achha", "theek", "thik", "haan", "nahi", "kaise", "kahan", "kab", "abhi", "bas",
            "thoda", "neend", "raha", "rahi", "rahe", "gaya", "gayi", "ke", "ki", "ka", "ko", "se",
            "pe", "par", "mein", "le", "de", "do", "dekho", "dekhte", "rehna", "ghar", "gaana", "ro"
        )
    }
}
