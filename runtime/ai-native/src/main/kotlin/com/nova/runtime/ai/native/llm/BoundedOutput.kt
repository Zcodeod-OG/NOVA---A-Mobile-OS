package com.nova.runtime.ai.native.llm

import kotlinx.coroutines.CompletableDeferred

/**
 * Collects streamed model output and completes as soon as [maxTokens] pieces have arrived,
 * or the model finishes. The runtime streams about one token per piece.
 */
internal class BoundedOutput(private val maxTokens: Int) {
    private val text = StringBuilder()
    private var pieces = 0
    private val enough = CompletableDeferred<String>()
    private val finished = CompletableDeferred<Unit>()

    /** True once the model itself has stopped, not merely once enough text has arrived. */
    val isDone: Boolean get() = finished.isCompleted

    @Synchronized
    fun append(piece: String, done: Boolean) {
        if (!enough.isCompleted) {
            text.append(piece)
            pieces++
            if (done || pieces >= maxTokens) enough.complete(text.toString())
        }
        if (done) finished.complete(Unit)
    }

    suspend fun awaitText(): String = enough.await()

    suspend fun awaitDone() = finished.await()
}
