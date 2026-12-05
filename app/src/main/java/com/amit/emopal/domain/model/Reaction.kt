package com.amit.emopal.domain.model

/** A one-shot animation cue. Transient by design: it is never persisted. */
enum class Reaction {
    MUNCH, GIGGLE, SPARKLE, HEART, YAWN, WAKE_UP, GRUMPY, WINK, SILLY, SAD, CRY, SNEEZE;

    companion object {
        /**
         * What `express()` maps a model-supplied expression word to. Keyword match rather than an
         * exact lookup — the model paraphrases ("she looks sad", "aw that's sweet") about as often
         * as it sends a bare word from the tool description, and a miss here should just mean no
         * reaction plays, never a crash.
         */
        fun forExpression(word: String): Reaction? {
            val w = word.lowercase()
            return when {
                "wink" in w -> WINK
                "tongue" in w || "silly" in w -> SILLY
                "surpris" in w || "shock" in w -> SPARKLE
                "sleep" in w || "tired" in w || "yawn" in w -> YAWN
                "cry" in w || "tear" in w || "weep" in w || "sob" in w || "aansu" in w || "rona" in w -> CRY
                "sad" in w || "upset" in w -> SAD
                "love" in w || "kiss" in w || "hug" in w -> HEART
                "angry" in w || "mad" in w || "grump" in w -> GRUMPY
                "excit" in w || "alert" in w -> WAKE_UP
                "sneeze" in w || "achoo" in w -> SNEEZE
                "happy" in w || "laugh" in w || "giggle" in w -> GIGGLE
                else -> null
            }
        }
    }
}
