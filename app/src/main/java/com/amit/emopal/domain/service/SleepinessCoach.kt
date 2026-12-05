package com.amit.emopal.domain.service

import com.amit.emopal.domain.model.DriverLanguage

/**
 * One thing to say about the driver's sleepiness.
 *
 * - [line] is EMO's own fixed sentence in the driver's language, for the phone's offline voice.
 * - [modelHint] asks Gemini to say it instead, in whatever language the driver speaks
 *   (regional ones included), and lets it offer `findNearby` for a dhaba or petrol pump.
 * - [speakLocally]: SEVERE is said by the phone right away and never waits on the network;
 *   a warning that depends on a WebSocket isn't a warning.
 */
data class SleepinessPrompt(
    val level: SleepinessLevel,
    val urgent: Boolean,
    val speakLocally: Boolean,
    val line: String,
    val modelHint: String
)

/**
 * Decides when to speak up and how firmly, as sleepiness builds:
 *
 * - MILD (a yawn, eyes a little heavy): one light check-in: fresh air, some water.
 * - MODERATE (several yawns, a nod, heavy eyes): stop soon somewhere safe, wash your face;
 *   repeated every 3 minutes while it lasts.
 * - SEVERE (eyes shut over 1.2 s, repeated nods): urgent, out loud at once: pull over now;
 *   repeated every 45 s while it lasts.
 *
 * Says each level once on the way up, never nags at the same level faster than that, and
 * starts over if the driver recovers (signals age out after five minutes).
 */
class SleepinessCoach {
    private var spokenLevel = SleepinessLevel.ALERT
    private var lastSpokenAt: Long? = null
    private var severeCount = 0

    /** The highest level reached in this window, for the goodbye when watching ends. */
    var worstLevel = SleepinessLevel.ALERT
        private set

    fun next(assessment: SleepinessAssessment, language: DriverLanguage, now: Long): SleepinessPrompt? {
        val level = if (assessment.cue == SleepinessCue.MICROSLEEP) SleepinessLevel.SEVERE else assessment.level
        if (level > worstLevel) worstLevel = level
        if (level < spokenLevel) spokenLevel = level
        if (level == SleepinessLevel.ALERT) return null

        val since = lastSpokenAt?.let { now - it } ?: Long.MAX_VALUE
        val speak = when {
            // The first severe warning never waits on a gentler one just said.
            assessment.cue == SleepinessCue.MICROSLEEP ->
                spokenLevel < SleepinessLevel.SEVERE || since >= MICROSLEEP_REPEAT_MS
            level > spokenLevel -> since >= MIN_GAP_MS || level == SleepinessLevel.SEVERE
            level == SleepinessLevel.MODERATE -> since >= MODERATE_REPEAT_MS
            level == SleepinessLevel.SEVERE -> since >= SEVERE_REPEAT_MS
            else -> false
        }
        if (!speak) return null
        spokenLevel = level
        lastSpokenAt = now
        if (level == SleepinessLevel.SEVERE) severeCount++
        return prompt(level, assessment.signals, language)
    }

    private fun prompt(level: SleepinessLevel, s: SleepinessSignals, language: DriverLanguage): SleepinessPrompt {
        val seen = describe(s)
        return when (level) {
            SleepinessLevel.MILD -> SleepinessPrompt(
                level, urgent = false, speakLocally = false,
                line = MILD.getValue(language),
                modelHint = "camera, sleepiness watch: the driver is getting a little tired ($seen). " +
                    "One light, warm sentence in the language they've been speaking: some fresh " +
                    "air or a sip of water, and you're keeping watch. Don't lecture."
            )
            SleepinessLevel.MODERATE -> SleepinessPrompt(
                level, urgent = false, speakLocally = false,
                line = MODERATE.getValue(language),
                modelHint = "camera, sleepiness watch: the driver is getting sleepy ($seen). In the " +
                    "language they've been speaking, two short sentences, caring but clear: stop " +
                    "soon at a safe place like a dhaba, restaurant or petrol pump and wash their " +
                    "face; driving sleepy isn't safe. Offer to find the nearest one (findNearby)."
            )
            else -> SleepinessPrompt(
                level, urgent = true, speakLocally = true,
                line = (if (severeCount > 1) SEVERE_AGAIN else SEVERE).getValue(language),
                modelHint = "camera, sleepiness watch: SEVERE ($seen). You already warned them out " +
                    "loud to pull over now — don't repeat it. If they answer, help them stop: " +
                    "call findNearby for the nearest petrol pump, dhaba or restaurant and tell " +
                    "them how far it is. Keep it short and calm."
            )
        }
    }

    companion object {
        /** Plain English for the model, e.g. "3 yawns, a head nod, eyes heavy 18% of the last minute". */
        fun describe(s: SleepinessSignals): String = buildList {
            if (s.microsleeps > 0) add("eyes shut for over a second ${times(s.microsleeps)}")
            if (s.nods > 0) add("head nodded ${times(s.nods)}")
            if (s.yawns > 0) add("${s.yawns} yawn${if (s.yawns > 1) "s" else ""}")
            if (s.heavyEyes >= 0.05f) add("eyes heavy ${(s.heavyEyes * 100).toInt()}% of the last minute")
            if (s.lookAways > 0) add("looked away from the road ${times(s.lookAways)}")
        }.joinToString(", ").ifEmpty { "small signs" } + " in the last few minutes"

        private fun times(n: Int) = if (n == 1) "once" else "$n times"

        /** When the window runs out on a driver who was sleepy, one last word; null if they were fine. */
        fun expiredLine(worst: SleepinessLevel, language: DriverLanguage): String? = when {
            worst >= SleepinessLevel.MODERATE -> EXPIRED_TIRED.getValue(language)
            else -> EXPIRED_FINE.getValue(language)
        }

        const val MIN_GAP_MS = 60_000L
        const val MODERATE_REPEAT_MS = 3 * 60_000L
        const val SEVERE_REPEAT_MS = 45_000L
        const val MICROSLEEP_REPEAT_MS = 10_000L

        private val MILD = mapOf(
            DriverLanguage.ENGLISH to "Bit of a yawn there. Let some fresh air in, maybe a sip of water. I'm keeping watch.",
            DriverLanguage.HINGLISH to "Ubaasi aa rahi hai? Thodi khidki khol lijiye, thoda paani pi lijiye. Main dhyan rakh raha hoon.",
            DriverLanguage.HINDI to "उबासी आ रही है? थोड़ी खिड़की खोल लीजिए, थोड़ा पानी पी लीजिए। मैं ध्यान रख रहा हूँ।"
        )
        private val MODERATE = mapOf(
            DriverLanguage.ENGLISH to "You're getting sleepy. Please stop at the next safe place, a dhaba or a petrol pump, and wash your face. Driving like this isn't safe.",
            DriverLanguage.HINGLISH to "Aapko neend aa rahi hai. Agli safe jagah, koi dhaba ya petrol pump, dekh kar gaadi rok lijiye aur muh dho lijiye. Aise chalana sahi nahi hai.",
            DriverLanguage.HINDI to "आपको नींद आ रही है। अगली सुरक्षित जगह, कोई ढाबा या पेट्रोल पंप, देखकर गाड़ी रोक लीजिए और मुँह धो लीजिए। ऐसे चलाना सही नहीं है।"
        )
        private val SEVERE = mapOf(
            DriverLanguage.ENGLISH to "Your eyes are closing! Slow down and pull over somewhere safe, right now. Wash your face and rest a few minutes.",
            DriverLanguage.HINGLISH to "Aankhein band ho rahi hain! Dheere kijiye, kahin safe jagah dekh kar abhi gaadi rok lijiye. Aise zyada der chalana sahi nahi hai, muh dho lijiye.",
            DriverLanguage.HINDI to "आँखें बंद हो रही हैं! धीरे कीजिए, कहीं सुरक्षित जगह देखकर अभी गाड़ी रोक लीजिए। ऐसे ज़्यादा देर चलाना सही नहीं है, मुँह धो लीजिए।"
        )
        private val SEVERE_AGAIN = mapOf(
            DriverLanguage.ENGLISH to "Again, your eyes closed. Please pull over now. A short rest is worth it.",
            DriverLanguage.HINGLISH to "Phir se aankhein band hui hain. Please abhi gaadi side mein rokiye, thoda aaram zaroori hai.",
            DriverLanguage.HINDI to "फिर से आँखें बंद हुई हैं। कृपया अभी गाड़ी किनारे रोकिए, थोड़ा आराम ज़रूरी है।"
        )
        private val EXPIRED_TIRED = mapOf(
            DriverLanguage.ENGLISH to "I'm done watching for now, but you still seemed tired. Please take a break soon.",
            DriverLanguage.HINGLISH to "Main ab dekhna band kar raha hoon, par aap abhi bhi thake hue lag rahe the. Jaldi ek break le lijiye.",
            DriverLanguage.HINDI to "मैं अब देखना बंद कर रहा हूँ, पर आप अभी भी थके हुए लग रहे थे। जल्दी एक ब्रेक ले लीजिए।"
        )
        private val EXPIRED_FINE = mapOf(
            DriverLanguage.ENGLISH to "Okay, I've stopped watching. You looked fine.",
            DriverLanguage.HINGLISH to "Theek hai, maine dekhna band kar diya. Aap theek lag rahe the.",
            DriverLanguage.HINDI to "ठीक है, मैंने देखना बंद कर दिया। आप ठीक लग रहे थे।"
        )
    }
}
