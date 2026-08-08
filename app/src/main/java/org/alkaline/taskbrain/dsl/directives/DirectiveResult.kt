package org.alkaline.taskbrain.dsl.directives

import android.util.Log
import com.google.firebase.Timestamp
import org.alkaline.taskbrain.dsl.runtime.values.DslValue
import org.alkaline.taskbrain.dsl.runtime.values.ViewVal

/**
 * Types of warnings that can occur during directive execution.
 * Warnings indicate the directive executed but produced no meaningful result.
 */
enum class DirectiveWarningType(val displayMessage: String) {
    /** Lambda created but never called - has no effect */
    NO_EFFECT_LAMBDA("Uncalled lambda has no effect"),

    /** Pattern created but never used for matching */
    NO_EFFECT_PATTERN("Unused pattern has no effect")
}

/**
 * Represents a cached directive execution result stored in Firestore.
 *
 * Stored at: notes/{noteId}/directiveResults/{directiveHash}
 *
 * States:
 * - Success: result is non-null, error is null, warning is null
 * - Error: error is non-null
 * - Warning: warning is non-null (may also have result for display purposes)
 */
data class DirectiveResult(
    val result: Map<String, Any?>? = null,  // Serialized DslValue
    val executedAt: Timestamp? = null,
    val error: String? = null,
    val warning: DirectiveWarningType? = null,
    val collapsed: Boolean = true
) {
    /**
     * Deserialize the result to a DslValue.
     * @return The DslValue, or null if result is null or deserialization fails
     */
    fun toValue(): DslValue? {
        return result?.let {
            try {
                DslValue.deserialize(it)
            } catch (e: Exception) {
                Log.e("DirectiveResult", "Failed to deserialize result: type=${it["type"]}, error=${e.message}", e)
                null
            }
        }
    }

    /**
     * Get the display string for this result.
     * @param fallback Text to display if result has no value (not an error, just not computed)
     * @return Error message, warning message, computed value, or fallback
     */
    fun toDisplayString(fallback: String = "..."): String {
        return when {
            error != null -> if (isInvalidReferenceError(error)) INVALID_NOTE_DISPLAY else "Error: $error"
            warning != null -> "Warning: ${warning.displayMessage}"
            result != null -> toValue()?.toDisplayString() ?: "null"
            else -> fallback
        }
    }

    /** True if this result has a computed value (not an error, not pending) */
    val isComputed: Boolean
        get() = result != null && error == null

    /**
     * Error text cleaned for display: an unresolvable note/branch reference
     * collapses to the friendly [INVALID_NOTE_DISPLAY]; every other error passes
     * through unchanged. Null when there is no error. Route the error overlay /
     * edit row through this so a broken view/hopper shows `[invalid note]` rather
     * than the raw `Execution error: Invalid note: <id>`.
     */
    val displayError: String?
        get() = error?.let { if (isInvalidReferenceError(it)) INVALID_NOTE_DISPLAY else it }

    /**
     * Whether the generic [DirectiveEditRow] should be shown for this directive
     * when it is expanded (tapped open) in the main editor.
     *
     * A HEALTHY view directive hosts its OWN edit row inside
     * `ViewDirectiveInlineContent`, so the generic row is suppressed for it to
     * avoid a duplicate. Every other expanded directive needs the generic row —
     * INCLUDING a BROKEN view (e.g. `[view(hopper(note(id: "bad")))]` whose id
     * doesn't resolve): it has `error` set and no `ViewVal`, so it renders as the
     * red error overlay, which has NO edit row. The old gate detected "view" off
     * the source text alone and wrongly suppressed the generic row for broken
     * views too, leaving a tapped-open broken view expanded but blank and
     * uneditable (you couldn't fix the bad id). Suppress ONLY for a healthy view.
     */
    fun shouldShowGenericEditRow(): Boolean {
        if (collapsed) return false
        val isHealthyView = error == null && toValue() is ViewVal
        return !isHealthyView
    }

    /** True if this result has a warning */
    val hasWarning: Boolean
        get() = warning != null

    companion object {
        /**
         * Execution-error markers for an unresolvable note/branch reference.
         * Produced by the `note()` / `branch()` builtins
         * ([org.alkaline.taskbrain.dsl.builtins.NoteFunctions]) and recognized
         * here so a broken view/hopper shows a clean [INVALID_NOTE_DISPLAY]
         * instead of the raw (and, once `DirectiveFinder` wraps it, doubly
         * prefixed) `Execution error: Invalid note: <id>`.
         */
        const val INVALID_NOTE_ERROR = "Invalid note:"
        const val INVALID_BRANCH_ERROR = "Invalid branch:"

        /**
         * User-facing label for a broken note/branch reference. Parentheses, not
         * brackets — brackets read as directive source the user typed, but this is
         * a rendered status, not literal text.
         */
        const val INVALID_NOTE_DISPLAY = "(invalid note)"

        /** True when an execution error is an unresolvable note/branch reference. */
        fun isInvalidReferenceError(error: String): Boolean =
            error.contains(INVALID_NOTE_ERROR) || error.contains(INVALID_BRANCH_ERROR)

        /**
         * Create a DirectiveResult from a successful execution.
         *
         * @param value The computed value
         * @param collapsed Whether the result is collapsed in UI
         */
        fun success(
            value: DslValue,
            collapsed: Boolean = true
        ): DirectiveResult {
            return DirectiveResult(
                result = value.serialize(),
                error = null,
                collapsed = collapsed
            )
        }

        /**
         * Create a DirectiveResult from a failed execution.
         */
        fun failure(errorMessage: String, collapsed: Boolean = true): DirectiveResult {
            return DirectiveResult(
                result = null,
                error = errorMessage,
                collapsed = collapsed
            )
        }

        /**
         * Create a DirectiveResult with a warning.
         * The directive executed but produced no meaningful effect.
         */
        fun warning(warningType: DirectiveWarningType, collapsed: Boolean = true): DirectiveResult {
            return DirectiveResult(
                result = null,
                error = null,
                warning = warningType,
                collapsed = collapsed
            )
        }

        /**
         * FNV-1a 64-bit hash of directive source text.
         * Used as the cache key component (combined with noteId).
         * Identical algorithm on Android (Kotlin) and Web (TypeScript) for cross-platform consistency.
         */
        private const val FNV_OFFSET: Long = -3750763034362895579L // 0xcbf29ce484222325
        private const val FNV_PRIME: Long = 1099511628211L          // 0x00000100000001b3

        fun hashDirective(sourceText: String): String {
            var hash = FNV_OFFSET
            for (ch in sourceText) {
                hash = hash xor ch.code.toLong()
                hash *= FNV_PRIME
            }
            return hash.toULong().toString(16).padStart(16, '0')
        }
    }
}
