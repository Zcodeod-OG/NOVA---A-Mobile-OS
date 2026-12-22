package com.nova.runtime.ai.native.search

import com.nova.runtime.ai.model.LocalLlmEngine
import com.nova.runtime.ai.model.UnavailableLocalLlmEngine
import com.nova.runtime.storage.search.DocumentContentAnswerExtractor
import com.nova.runtime.storage.search.DocumentContentNormalizer
import com.nova.runtime.storage.search.DocumentDateIntelligence
import java.time.LocalDate
import java.util.Collections

/**
 * Builds user-facing document answers from retrieved content snippets only.
 * Optional on-device LLM may rewrite/structure the snippet; ungrounded output is rejected.
 */
class GroundedDocumentAnswerService(
    private val localLlmEngine: LocalLlmEngine = UnavailableLocalLlmEngine,
) {
    /** Keyed by the full prompt, so a changed file or question never reuses an old answer. */
    private val generatedAnswers = Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(GENERATED_CACHE_MAX + 1, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
                size > GENERATED_CACHE_MAX
        },
    )

    suspend fun answer(
        query: String,
        contentSnippet: String?,
        sourceFileName: String?,
        sourceModifiedAt: Long?,
        answerMode: String = ANSWER_MODE_QA,
        referenceDate: LocalDate = LocalDate.now(),
    ): String {
        val snippet = contentSnippet?.trim()?.takeIf { it.isNotBlank() }
        if (snippet == null || !DocumentContentNormalizer.isGroundedAnswerable(snippet)) {
            return DocumentDateIntelligence.unreadableContentMessage(
                query = query,
                sourceFileName = sourceFileName,
                sourceModifiedAt = sourceModifiedAt,
                reason = if (DocumentContentAnswerExtractor.isTimetableQuery(query)) {
                    DocumentDateIntelligence.UnreadableReason.NO_DAY_SECTION
                } else {
                    DocumentDateIntelligence.UnreadableReason.CONTENT_UNREADABLE
                },
                today = referenceDate,
            )
        }

        if (answerMode == ANSWER_MODE_EXTRACT) {
            return DocumentDateIntelligence.withSourceAttribution(
                answer = snippet,
                fileName = sourceFileName,
                modifiedAtMillis = sourceModifiedAt,
            )
        }

        val extractive = DocumentDateIntelligence.formatAnswer(
            query = query,
            snippet = snippet,
            sourceFileName = sourceFileName,
            sourceModifiedAt = sourceModifiedAt,
            today = referenceDate,
        )

        if (shouldSkipLlmRewrite(query, snippet) || !localLlmEngine.isAvailable()) return extractive

        val prompt = buildGroundedPrompt(
            query = query,
            snippet = snippet.take(MAX_CONTEXT_CHARS),
            sourceFileName = sourceFileName,
        )
        val generated = generateCached(prompt)
        if (generated.isBlank()) return extractive
        if (looksUngrounded(generated, snippet)) return extractive
        if (looksLikeRefusal(generated)) {
            return DocumentDateIntelligence.unreadableContentMessage(
                query = query,
                sourceFileName = sourceFileName,
                sourceModifiedAt = sourceModifiedAt,
                reason = DocumentDateIntelligence.UnreadableReason.CONTENT_UNREADABLE,
                today = referenceDate,
            )
        }

        val attributed = DocumentDateIntelligence.formatAnswer(
            query = query,
            snippet = generated.take(MAX_ANSWER_CHARS),
            sourceFileName = sourceFileName,
            sourceModifiedAt = sourceModifiedAt,
            today = referenceDate,
        )
        // If formatAnswer wraps timetable heuristics poorly around LLM prose, keep LLM + attribution.
        return if (DocumentContentNormalizer.isGroundedAnswerable(attributed)) {
            attributed
        } else {
            extractive
        }
    }

    private suspend fun generateCached(prompt: String): String {
        generatedAnswers[prompt]?.let { return it }
        val generated = localLlmEngine.generate(prompt, MAX_ANSWER_TOKENS)?.trim().orEmpty()
        if (generated.isNotBlank()) generatedAnswers[prompt] = generated
        return generated
    }

    private fun shouldSkipLlmRewrite(query: String, snippet: String): Boolean {
        if (!DocumentContentNormalizer.isGroundedAnswerable(snippet)) return false
        val lower = query.lowercase()
        val isMenuQuery = "menu" in lower || "mess" in lower ||
            DocumentDateIntelligence.detectMealType(query) != null
        val isTimetableQuery = DocumentContentAnswerExtractor.isTimetableQuery(query)
        val isSlotQuery = DocumentContentAnswerExtractor.parseTimeRange(query) != null
        return isMenuQuery || isTimetableQuery || isSlotQuery
    }

    private fun buildGroundedPrompt(
        query: String,
        snippet: String,
        sourceFileName: String?,
    ): String {
        val source = sourceFileName?.takeIf { it.isNotBlank() } ?: "document"
        // Joined line by line: trimIndent() after interpolating a multi-line snippet strips
        // nothing, which sent the source indentation to the model as extra tokens.
        return listOf(
            "You are NOVA, an on-device assistant. Answer ONLY using the document context below.",
            "If the context does not contain the answer, reply exactly: NOT_IN_DOCUMENT",
            "Do not invent times, courses, rooms, or menus. Prefer short factual bullets.",
            "",
            "Source file: $source",
            "User question: $query",
            "",
            "Document context:",
            "---",
            snippet,
            "---",
            "",
            "Answer:",
        ).joinToString("\n")
    }

    private fun looksLikeRefusal(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("not_in_document") ||
            lower.contains("not in document")
    }

    private fun looksUngrounded(answer: String, snippet: String): Boolean {
        val answerTokens = tokenize(answer)
        if (answerTokens.isEmpty()) return true
        val snippetTokens = tokenize(snippet)
        if (snippetTokens.isEmpty()) return true
        val overlap = answerTokens.count { it in snippetTokens }
        val ratio = overlap.toDouble() / answerTokens.size.toDouble()
        return ratio < MIN_TOKEN_OVERLAP
    }

    private fun tokenize(text: String): Set<String> =
        text.lowercase()
            .split(Regex("""[^a-z0-9]+"""))
            .filter { it.length >= 3 }
            .toSet()

    companion object {
        const val ANSWER_MODE_QA = "qa"
        const val ANSWER_MODE_EXTRACT = "extract"
        /** Prompt and answer share the engine's 1024-token window. */
        private const val MAX_CONTEXT_CHARS = 2_400
        /** The feed shows 400 characters of an answer, so decoding further is wasted time. */
        private const val MAX_ANSWER_TOKENS = 192
        private const val GENERATED_CACHE_MAX = 16
        private const val MAX_ANSWER_CHARS = 1_200
        private const val MIN_TOKEN_OVERLAP = 0.18
    }
}
