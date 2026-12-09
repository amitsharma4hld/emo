package com.amit.emopal.data.ai

import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.model.DriverLanguage

/**
 * What EMO says after an on-device shortcut, with no model in the loop.
 *
 * The app's command results are written for a model to rephrase ("Watching for 15 minutes: eyes,
 * yawns… Tell them you're keeping an eye on them"), so reading them aloud as they are would be
 * wrong. A known result gets a short fixed line in the driver's language; anything else (a
 * failure, a permission prompt) is said as the app wrote it.
 */
object ShortcutReplies {

    fun line(command: PetCommand, result: String?, language: DriverLanguage): String {
        if (result == null) return pick(language, "माफ़ कीजिए, अभी नहीं हो पाया।", "Sorry, abhi nahi ho paaya.", "Sorry, that didn't work just now.")
        return when (command) {
            is PetCommand.Mute -> if (result.startsWith("Okay, quiet")) pick(
                language,
                "ठीक है, ${command.minutes} मिनट चुप रहूँगा।",
                "Theek hai, ${command.minutes} minute chup rahunga.",
                "Okay, quiet for ${command.minutes} minutes."
            ) else result
            is PetCommand.WatchMe -> if (result.startsWith("Watching")) pick(
                language,
                "ठीक है, मैं आप पर नज़र रख रहा हूँ। रुकना हो तो बस बोल दीजिए।",
                "Theek hai, main aap par nazar rakh raha hoon. Rukna ho toh bas bol dijiye.",
                "Okay, I'm keeping an eye on you. Just say when to stop."
            ) else result
            PetCommand.CurrentSpeed -> speed(result, language)
            PetCommand.PauseMedia -> when (result) {
                "Paused." -> pick(language, "रोक दिया।", "Rok diya.", "Paused.")
                "Nothing to pause." -> pick(language, "अभी कुछ चल ही नहीं रहा।", "Abhi kuch chal hi nahi raha.", "Nothing's playing.")
                else -> result
            }
            is PetCommand.NavigateTo -> NAVIGATING.matchEntire(result)?.groupValues?.get(1)?.let { place ->
                pick(language, "$place का रास्ता शुरू कर दिया।", "$place ka raasta shuru kar diya.", "Starting navigation to $place.")
            } ?: result
            else -> result
        }
    }

    private fun speed(result: String, language: DriverLanguage): String {
        KMH.find(result)?.groupValues?.get(1)?.let { kmh ->
            return pick(language, "अभी लगभग $kmh किलोमीटर प्रति घंटा।", "Abhi lagbhag $kmh km per hour.", "About $kmh km/h right now.")
        }
        return when {
            result.contains("standing still") ->
                pick(language, "गाड़ी अभी रुकी हुई है।", "Gaadi abhi ruki hui hai.", "We're standing still.")
            result.contains("hasn't got a speed") ->
                pick(language, "GPS को अभी स्पीड नहीं मिली, कुछ सेकंड में मिल जाएगी।", "GPS ko abhi speed nahi mili, kuch second mein mil jayegi.", "GPS doesn't have a speed yet; give it a few seconds.")
            else -> result
        }
    }

    private fun pick(language: DriverLanguage, hindi: String, hinglish: String, english: String) = when (language) {
        DriverLanguage.HINDI -> hindi
        DriverLanguage.HINGLISH -> hinglish
        DriverLanguage.ENGLISH -> english
    }

    private val KMH = Regex("""About (\d+) km/h""")
    private val NAVIGATING = Regex("""Navigation started to (.+)\.""")
}
