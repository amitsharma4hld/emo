package com.amit.emopal.data.ai

import android.util.Log
import com.amit.emopal.domain.model.WebAnswer
import com.amit.emopal.domain.model.WebSource
import com.amit.emopal.domain.ports.WebSearcher
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/**
 * [WebSearcher] as one Google-Search-grounded Gemini call, through [GeminiClient] like every other
 * Gemini request. Runs inside a conversation turn that is already waiting on it, so it gets a
 * short budget of its own: a slow search should fail and let EMO say so, not eat the whole turn.
 */
@Singleton
class GeminiWebSearcher @Inject constructor(
    private val gemini: GeminiClient
) : WebSearcher {

    override suspend fun search(query: String): WebAnswer? = try {
        val response = gemini.generateContent(
            contents = listOf(content { text(query) }),
            systemInstruction = SYSTEM,
            tools = listOf(Tool.googleSearch()),
            temperature = 0.2f,
            maxTokens = 600,
            policy = POLICY,
            caller = "webSearch"
        )
        val answer = response.text?.trim()
        Log.d(TAG, "search(\"$query\") -> ${answer?.length ?: 0} chars, ${response.groundingSources.size} source(s)")
        answer?.takeIf { it.isNotEmpty() }?.let {
            WebAnswer(
                answer = it,
                sources = response.groundingSources
                    .distinctBy { (_, url) -> url }
                    .take(MAX_SOURCES)
                    .map { (title, url) -> WebSource(title, url) }
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "search(\"$query\") failed", e)
        null
    }

    private companion object {
        const val TAG = "GeminiWebSearcher"
        const val MAX_SOURCES = 5
        const val SYSTEM = "Answer the question using Google Search. Reply in a few plain " +
            "sentences of facts with numbers and dates where they matter — no markdown, no " +
            "lists, no links. If the results don't answer it, say what you found instead."
        val POLICY = GeminiCallPolicy(
            callTimeoutMs = 12_000L,
            totalTimeoutMs = 16_000L,
            busyRetryRounds = 0
        )
    }
}
