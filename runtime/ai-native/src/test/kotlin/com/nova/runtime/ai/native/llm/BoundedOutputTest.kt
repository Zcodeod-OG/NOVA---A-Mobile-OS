package com.nova.runtime.ai.native.llm

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundedOutputTest {
    @Test
    fun returnsAtLimitWithoutWaitingForModel() = runTest {
        val output = BoundedOutput(maxTokens = 2)
        output.append("a", done = false)
        output.append("b", done = false)

        assertEquals("ab", output.awaitText())
        assertFalse(output.isDone)

        output.append("c", done = true)
        assertEquals("ab", output.awaitText())
        assertTrue(output.isDone)
    }

    @Test
    fun returnsWholeAnswerWhenModelStopsFirst() = runTest {
        val output = BoundedOutput(maxTokens = 10)
        output.append("short", done = false)
        output.append("", done = true)

        assertEquals("short", output.awaitText())
        assertTrue(output.isDone)
    }
}
