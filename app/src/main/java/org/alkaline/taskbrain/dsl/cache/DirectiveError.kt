package org.alkaline.taskbrain.dsl.cache

/**
 * Represents an error that occurred during directive execution.
 *
 * Errors are categorized by whether they are deterministic (will always occur
 * given the same input) or non-deterministic (might succeed on retry).
 *
 * Error classification for caching.
 *
 * Deterministic errors are cached because re-execution will produce the same error.
 * Non-deterministic errors are NOT cached - retry on next staleness check.
 */
sealed class DirectiveError {
    abstract val message: String
    abstract val position: Int?
    abstract val isDeterministic: Boolean

    /**
     * Returns a user-friendly description of this error.
     */
    open fun describe(): String {
        val posInfo = position?.let { " at position $it" } ?: ""
        return "$message$posInfo"
    }
}

// region Deterministic Errors (Cached)

/**
 * Syntax error in directive code.
 * Always deterministic - same code will always produce same syntax error.
 */
data class SyntaxError(
    override val message: String,
    override val position: Int? = null
) : DirectiveError() {
    override val isDeterministic: Boolean = true
}

/**
 * Type error - wrong type used in operation.
 * Always deterministic - same types will always produce same error.
 */
data class TypeError(
    override val message: String,
    override val position: Int? = null
) : DirectiveError() {
    override val isDeterministic: Boolean = true
}

/**
 * Argument error - missing or invalid arguments.
 * Always deterministic - same arguments will always produce same error.
 */
data class ArgumentError(
    override val message: String,
    override val position: Int? = null
) : DirectiveError() {
    override val isDeterministic: Boolean = true
}

/**
 * Field access error - invalid property or method access.
 * Always deterministic - same access will always produce same error.
 */
data class FieldAccessError(
    override val message: String,
    override val position: Int? = null
) : DirectiveError() {
    override val isDeterministic: Boolean = true
}

/**
 * Validation error - directive violates validation rules.
 * Examples: bare time values, top-level mutations without button/schedule.
 * Always deterministic - same code will always fail validation.
 */
data class ValidationError(
    override val message: String,
    override val position: Int? = null
) : DirectiveError() {
    override val isDeterministic: Boolean = true
}

/**
 * Unknown function or variable error.
 * Always deterministic - same name will always be unknown.
 */
data class UnknownIdentifierError(
    override val message: String,
    override val position: Int? = null
) : DirectiveError() {
    override val isDeterministic: Boolean = true
}

/**
 * Circular dependency error (e.g., in view rendering).
 * Always deterministic - same structure will always cause cycle.
 */
data class CircularDependencyError(
    override val message: String,
    override val position: Int? = null
) : DirectiveError() {
    override val isDeterministic: Boolean = true
}

/**
 * Division by zero or similar arithmetic error.
 * Deterministic for constant expressions, but could be non-deterministic
 * if divisor comes from external data. Treated as deterministic for simplicity.
 */
data class ArithmeticError(
    override val message: String,
    override val position: Int? = null
) : DirectiveError() {
    override val isDeterministic: Boolean = true
}

// endregion

// region Non-Deterministic Errors (Not Cached)

/**
 * Network error - connection failed, timeout, etc.
 * Non-deterministic - might succeed on retry.
 */
data class NetworkError(
    override val message: String,
    override val position: Int? = null
) : DirectiveError() {
    override val isDeterministic: Boolean = false
}

/**
 * Timeout error - operation took too long.
 * Non-deterministic - might succeed faster on retry.
 */
data class TimeoutError(
    override val message: String,
    override val position: Int? = null
) : DirectiveError() {
    override val isDeterministic: Boolean = false
}

/**
 * Resource unavailable error - note not found, file not accessible, etc.
 * Non-deterministic - resource might be created/available later.
 */
data class ResourceUnavailableError(
    override val message: String,
    override val position: Int? = null
) : DirectiveError() {
    override val isDeterministic: Boolean = false
}

/**
 * Permission error - user lacks permission for operation.
 * Non-deterministic - permissions might be granted later.
 */
data class PermissionError(
    override val message: String,
    override val position: Int? = null
) : DirectiveError() {
    override val isDeterministic: Boolean = false
}

/**
 * External service error - third-party service failed.
 * Non-deterministic - service might recover.
 */
data class ExternalServiceError(
    override val message: String,
    override val position: Int? = null
) : DirectiveError() {
    override val isDeterministic: Boolean = false
}

// endregion

// region Conversion Utilities

/**
 * Factory methods for creating DirectiveError from exceptions.
 */
object DirectiveErrorFactory {

    /**
     * Convert a Kotlin exception to an appropriate DirectiveError.
     * Analyzes the exception type and message to classify it.
     */
    fun fromException(e: Throwable, position: Int? = null): DirectiveError {
        val message = e.message ?: e::class.simpleName ?: "Unknown error"

        return when {
            // Check exception type first
            e is java.net.UnknownHostException ||
            e is java.net.ConnectException ||
            e is java.net.SocketException -> NetworkError(message, position)

            e is java.net.SocketTimeoutException ||
            e is java.util.concurrent.TimeoutException -> TimeoutError(message, position)

            e is java.io.FileNotFoundException ||
            e is java.util.NoSuchElementException -> ResourceUnavailableError(message, position)

            e is SecurityException ||
            e is java.nio.file.AccessDeniedException -> PermissionError(message, position)

            e is IllegalArgumentException -> ArgumentError(message, position)

            e is ArithmeticException -> ArithmeticError(message, position)

            // Analyze message for classification hints
            message.contains("syntax", ignoreCase = true) ||
            message.contains("parse", ignoreCase = true) ||
            message.contains("unexpected", ignoreCase = true) -> SyntaxError(message, position)

            message.contains("type", ignoreCase = true) ||
            message.contains("must be a", ignoreCase = true) ||
            message.contains("expected", ignoreCase = true) -> TypeError(message, position)

            message.contains("argument", ignoreCase = true) ||
            message.contains("missing", ignoreCase = true) ||
            message.contains("requires", ignoreCase = true) -> ArgumentError(message, position)

            message.contains("unknown", ignoreCase = true) ||
            message.contains("not found", ignoreCase = true) &&
                !message.contains("note", ignoreCase = true) -> UnknownIdentifierError(message, position)

            message.contains("circular", ignoreCase = true) ||
            message.contains("cycle", ignoreCase = true) -> CircularDependencyError(message, position)

            message.contains("property", ignoreCase = true) ||
            message.contains("field", ignoreCase = true) ||
            message.contains("method", ignoreCase = true) -> FieldAccessError(message, position)

            message.contains("validation", ignoreCase = true) ||
            message.contains("bare time", ignoreCase = true) ||
            message.contains("requires button", ignoreCase = true) ||
            message.contains("requires schedule", ignoreCase = true) -> ValidationError(message, position)

            message.contains("network", ignoreCase = true) ||
            message.contains("connection", ignoreCase = true) -> NetworkError(message, position)

            message.contains("timeout", ignoreCase = true) -> TimeoutError(message, position)

            message.contains("permission", ignoreCase = true) ||
            message.contains("access denied", ignoreCase = true) -> PermissionError(message, position)

            message.contains("not found", ignoreCase = true) ||
            message.contains("does not exist", ignoreCase = true) -> ResourceUnavailableError(message, position)

            // Default to deterministic error (conservative - will cache)
            // This is safe because re-execution will still produce an error
            else -> TypeError(message, position)
        }
    }

    /**
     * Create a syntax error from a parse exception.
     */
    fun fromParseException(message: String, position: Int? = null): SyntaxError {
        return SyntaxError(message, position)
    }

    /**
     * Map a typed origin [DirectiveErrorKind] (tagged where the failure was thrown) to
     * its rich [DirectiveError]. Preferred over [fromExecutionException] when the kind is
     * known, so classification doesn't depend on the error message wording.
     */
    fun fromKind(
        kind: org.alkaline.taskbrain.dsl.directives.DirectiveErrorKind,
        message: String,
        position: Int? = null
    ): DirectiveError = when (kind) {
        org.alkaline.taskbrain.dsl.directives.DirectiveErrorKind.SYNTAX -> SyntaxError(message, position)
    }

    /**
     * Create an appropriate error from an execution exception.
     * Analyzes the message to determine the error category.
     */
    fun fromExecutionException(message: String, position: Int? = null): DirectiveError {
        // Case-insensitive, same rules and order as web classifyError; pinned by the shared
        // corpus dsl-conformance/error-classification.json. Classification decides cache vs retry.
        val msg = message.lowercase()
        return when {
            "unknown function or variable" in msg -> UnknownIdentifierError(message, position)
            // Check ArgumentError before TypeError since "requires X arguments, got Y" is an argument error
            "requires" in msg && "argument" in msg -> ArgumentError(message, position)
            "must be a" in msg || "got " in msg -> TypeError(message, position)
            "missing" in msg -> ArgumentError(message, position)
            "unknown property" in msg || "unknown method" in msg -> FieldAccessError(message, position)
            "circular" in msg -> CircularDependencyError(message, position)
            "division by zero" in msg || "modulo by zero" in msg -> ArithmeticError(message, position)
            "note not found" in msg || "does not exist" in msg -> ResourceUnavailableError(message, position)
            "failed to create note" in msg -> ExternalServiceError(message, position)
            "syntax" in msg || "parse" in msg || "unexpected" in msg -> SyntaxError(message, position)
            "network" in msg || "connection" in msg -> NetworkError(message, position)
            "timeout" in msg -> TimeoutError(message, position)
            "permission" in msg || "access denied" in msg -> PermissionError(message, position)
            "validation" in msg || "bare time" in msg || "requires button" in msg -> ValidationError(message, position)
            else -> TypeError(message, position)  // Default to deterministic (conservative: caches)
        }
    }
}

// endregion
