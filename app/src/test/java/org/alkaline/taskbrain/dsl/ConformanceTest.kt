package org.alkaline.taskbrain.dsl

import org.alkaline.taskbrain.testutil.testNote
import org.alkaline.taskbrain.data.Note
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.dsl.language.Lexer
import org.alkaline.taskbrain.dsl.language.Parser
import org.alkaline.taskbrain.dsl.runtime.Environment
import org.alkaline.taskbrain.dsl.runtime.Executor
import org.alkaline.taskbrain.dsl.runtime.NoteContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

/**
 * Executes dsl-conformance/corpus.json. Reads the same corpus as the web Vitest runner
 * (`web/src/__tests__/dsl/Conformance.test.ts`). Format: `dsl-conformance/README.md`.
 */
class ConformanceTest {

    @Test
    fun `corpus matches expected results on Android`() {
        val corpus = loadCorpus()
        val cases = corpus.getJSONArray("cases")
        // Guard against a corpus refactor accidentally emptying `cases` — the
        // runner would otherwise pass trivially with zero assertions.
        check(cases.length() > 0) { "Conformance corpus has no `cases` — refusing to false-pass." }
        val failures = mutableListOf<String>()

        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val name = case.getString("name")
            try {
                runCase(case)
            } catch (t: Throwable) {
                failures += "[$name] ${t.message}"
            }
        }

        if (failures.isNotEmpty()) {
            throw AssertionError(
                "DSL conformance failures (${failures.size}/${cases.length()}):\n" +
                    failures.joinToString("\n")
            )
        }
    }

    private fun runCase(case: JSONObject) {
        val source = case.getString("directive")
        val env = buildEnv(case.optJSONObject("env"))

        val tokens = Lexer(source).tokenize()
        val directive = Parser(tokens, source).parseDirective()
        val executor = Executor()
        val result = executor.execute(directive, env.withExecutor(executor))

        val actual = normalize(result.serialize())
        val expected = normalize(jsonObjectToMap(case.getJSONObject("expected")))

        assertEquals(expected, actual)
        // How the value renders in a chip; pinned so display can't drift by platform.
        if (case.has("expectedDisplay")) assertEquals(case.getString("expectedDisplay"), result.toDisplayString())
    }

    private fun buildEnv(spec: JSONObject?): Environment {
        // Construct from NoteContext so mockedTime + currentNote can both be
        // set in a single root env (Environment has no instance .withCurrentNote).
        val mockedTime = spec?.optString("mockedTime")?.takeIf { it.isNotEmpty() }
        val currentNote = spec?.optJSONObject("currentNote")?.let(::noteFromSpec)
        val notes = spec?.optJSONArray("notes")?.let { arr ->
            (0 until arr.length()).map { noteFromSpec(arr.getJSONObject(it)) }
        }
        return Environment(NoteContext(
            currentNote = currentNote,
            notes = notes,
            mockedTime = mockedTime?.let { LocalDateTime.parse(it) }
        ))
    }

    private fun noteFromSpec(spec: JSONObject): Note {
        // Optional per-line structure (branchId + structural parent) — needed by
        // builtins like `hopper` that walk a note's child tree. Omitted → lines
        // defaults to null (a single joined-content line, per the factory).
        val lines = spec.optJSONArray("lines")?.let { arr ->
            (0 until arr.length()).map { i ->
                val l = arr.getJSONObject(i)
                NoteLine(
                    content = l.getString("content"),
                    branchId = l.getString("branchId"),
                    parentBranchId = if (l.has("parentBranchId") && !l.isNull("parentBranchId")) {
                        l.getString("parentBranchId")
                    } else null,
                )
            }
        }
        return testNote(
            id = spec.getString("id"),
            userId = "conformance-user",
            path = spec.optString("path", ""),
            text = spec.optString("content", ""),
            lines = lines,
        )
    }

    /**
     * Coerce integer-valued doubles to Long so `5` (web/JSON) compares equal
     * to `5.0` (Android NumberVal value, always Double). Recurses through
     * map/list children.
     */
    private fun normalize(value: Any?): Any? = when (value) {
        is Number -> {
            val d = value.toDouble()
            if (d == d.toLong().toDouble()) d.toLong() else d
        }
        is Map<*, *> -> value.entries.associate { (k, v) -> k to normalize(v) }
        is List<*> -> value.map { normalize(it) }
        else -> value
    }

    private fun jsonObjectToMap(obj: JSONObject): Map<String, Any?> {
        val out = mutableMapOf<String, Any?>()
        for (key in obj.keys()) out[key] = jsonValueToKotlin(obj.get(key))
        return out
    }

    private fun jsonArrayToList(arr: JSONArray): List<Any?> =
        (0 until arr.length()).map { jsonValueToKotlin(arr.get(it)) }

    private fun jsonValueToKotlin(v: Any?): Any? = when (v) {
        JSONObject.NULL -> null
        is JSONObject -> jsonObjectToMap(v)
        is JSONArray -> jsonArrayToList(v)
        else -> v
    }

    private fun loadCorpus(): JSONObject {
        // Gradle runs JVM unit tests with cwd = app/. The corpus lives at the
        // repo root in dsl-conformance/.
        val candidates = listOf(
            "../dsl-conformance/corpus.json",
            "dsl-conformance/corpus.json",
        )
        for (path in candidates) {
            val f = File(path)
            if (f.exists()) return JSONObject(f.readText())
        }
        throw IllegalStateException(
            "Conformance corpus not found. cwd=${File(".").absolutePath}, " +
                "tried=$candidates"
        )
    }
}
