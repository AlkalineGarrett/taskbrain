package org.alkaline.taskbrain.dsl

import org.alkaline.taskbrain.dsl.cache.DirectiveErrorFactory
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Shared with web (DirectiveErrorClassification.test.ts): both platforms must classify every
 * message the same way, since classification decides cache-vs-retry.
 */
class DirectiveErrorClassificationTest {
    @Test fun `classifies the shared corpus like web`() {
        val file = listOf("../dsl-conformance/error-classification.json", "dsl-conformance/error-classification.json")
            .map(::File).first { it.exists() }
        val cases = JSONObject(file.readText()).getJSONArray("cases")
        check(cases.length() > 0)
        val mismatches = (0 until cases.length()).mapNotNull { i ->
            val case = cases.getJSONObject(i)
            val error = DirectiveErrorFactory.fromExecutionException(case.getString("message"))
            val actual = error::class.simpleName to error.isDeterministic
            val expected = case.getString("kind") to case.getBoolean("deterministic")
            if (actual == expected) null else "${case.getString("message")}: expected $expected, got $actual"
        }
        assertEquals(emptyList<String>(), mismatches)
    }
}
