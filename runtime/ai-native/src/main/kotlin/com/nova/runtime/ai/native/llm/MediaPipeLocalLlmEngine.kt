package com.nova.runtime.ai.native.llm

import android.content.Context
import android.util.Log
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import com.nova.runtime.ai.model.LocalLlmEngine
import com.nova.runtime.ai.model.ModelAssetPaths
import com.nova.runtime.ai.model.ModelLoader
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * MediaPipe LLM Inference backed by a local Gemma `.task` model.
 * Used only for grounded RAG over retrieved document text — never as a free-form oracle.
 */
class MediaPipeLocalLlmEngine(
    private val context: Context,
    private val modelLoader: ModelLoader,
    private val modelFileName: String = ModelAssetPaths.GEMMA_TASK_MODEL,
) : LocalLlmEngine {
    private val mutex = Mutex()
    private val inferenceRef = AtomicReference<LlmInference?>(null)

    override fun isAvailable(): Boolean {
        val file = modelFile()
        if (file.isFile && file.length() >= ModelAssetPaths.GEMMA_TASK_MIN_BYTES) return true
        return hasBundledAsset()
    }

    override suspend fun generate(prompt: String, maxTokens: Int): String? =
        withContext(Dispatchers.Default) {
            if (prompt.isBlank()) return@withContext null
            modelLoader.resolvePath(modelFileName)
            if (!modelFile().isFile || modelFile().length() < ModelAssetPaths.GEMMA_TASK_MIN_BYTES) {
                return@withContext null
            }
            mutex.withLock {
                try {
                    val llm = ensureInference() ?: return@withLock null
                    generateBounded(llm, prompt, maxTokens).trim().takeIf { it.isNotBlank() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    Log.w(TAG, "MediaPipe generate failed: ${e.message}")
                    closeInference()
                    null
                }
            }
        }

    /**
     * MediaPipe has no output limit (its maxTokens covers prompt and answer together), so
     * decoding is stopped from here once the answer is long enough or the caller gives up.
     */
    private suspend fun generateBounded(llm: LlmInference, prompt: String, maxTokens: Int): String {
        val session = LlmInferenceSession.createFromOptions(
            llm,
            LlmInferenceSession.LlmInferenceSessionOptions.builder().build(),
        )
        val output = BoundedOutput(maxTokens)
        var started = false
        try {
            session.addQueryChunk(prompt)
            session.generateResponseAsync { partial, done -> output.append(partial.orEmpty(), done) }
            started = true
            return output.awaitText()
        } finally {
            withContext(NonCancellable) {
                if (started && !output.isDone) {
                    session.cancelGenerateResponseAsync()
                }
                // A session must not be closed while native decoding still runs.
                val idle = !started || withTimeoutOrNull(CANCEL_DRAIN_MS) { output.awaitDone() } != null
                if (idle) {
                    session.close()
                } else {
                    Log.w(TAG, "MediaPipe did not confirm cancellation; leaving session open")
                }
            }
        }
    }

    suspend fun preWarm() {
        withContext(Dispatchers.Default) {
            if (!isAvailable()) return@withContext
            mutex.withLock {
                ensureInference()
            }
        }
    }

    private fun ensureInference(): LlmInference? {
        inferenceRef.get()?.let { return it }
        val path = modelFile().absolutePath
        return runCatching {
            val options = LlmInference.LlmInferenceOptions.builder()
                .setModelPath(path)
                .setMaxTokens(CONTEXT_TOKENS)
                .build()
            val created = LlmInference.createFromOptions(context.applicationContext, options)
            inferenceRef.set(created)
            Log.i(TAG, "MediaPipe LLM ready path=$path")
            created
        }.onFailure { e ->
            Log.w(TAG, "MediaPipe LLM init failed: ${e.message}")
        }.getOrNull()
    }

    private fun closeInference() {
        val current = inferenceRef.getAndSet(null) ?: return
        runCatching { current.close() }
    }

    private fun modelFile(): File = File(File(context.filesDir, "models"), modelFileName)

    private fun hasBundledAsset(): Boolean =
        runCatching {
            context.assets.open("models/$modelFileName").use { }
            true
        }.getOrDefault(false)

    companion object {
        private const val TAG = "NOVA/MediaPipeLLM"
        private const val CONTEXT_TOKENS = 1024
        private const val CANCEL_DRAIN_MS = 5_000L
    }
}
