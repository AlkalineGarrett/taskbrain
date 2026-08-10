package org.alkaline.taskbrain.dsl.language

/**
 * Analyzes AST expressions for idempotency and mutation safety.
 *
 * Idempotency rules:
 * - Idempotent mutations (allowed at top-level): property assignments (.path, .name)
 * - Non-idempotent mutations (require button/schedule): .append(), new()
 * - Idempotent operations: maybe_new(), find(), calculations, property access
 * - Propagation: A StatementList is non-idempotent if any statement is non-idempotent
 *
 * Mutation safety rules:
 * - Property assignments (.path, .name) must be wrapped in once{...} to prevent
 *   unintended re-execution when cache becomes stale due to user edits
 *
 * Non-idempotent directives at top-level will show an error suggesting
 * to use `button` or `schedule` constructs.
 */
object IdempotencyAnalyzer {

    /**
     * Result of idempotency analysis.
     */
    data class AnalysisResult(
        val isIdempotent: Boolean,
        val nonIdempotentReason: String? = null
    ) {
        companion object {
            val IDEMPOTENT = AnalysisResult(true)
            fun nonIdempotent(reason: String) = AnalysisResult(false, reason)
        }
    }

    /**
     * Non-idempotent method names that require explicit triggers.
     */
    private val NON_IDEMPOTENT_METHODS = setOf("append")

    /**
     * Non-idempotent function names that require explicit triggers.
     */
    private val NON_IDEMPOTENT_FUNCTIONS = setOf("new")

    /**
     * Functions that wrap non-idempotent actions and make them safe.
     * These are idempotent themselves (creating a button/schedule value is idempotent)
     * and they don't recurse into their action argument for idempotency analysis.
     */
    private val ACTION_WRAPPER_FUNCTIONS = setOf("button", "schedule")

    /**
     * Idempotent property names that can be assigned at top-level.
     * These set a value, so repeated execution produces the same result.
     */
    private val IDEMPOTENT_PROPERTIES = setOf("path", "name")

    /**
     * Analyze an expression for idempotency.
     *
     * Added LambdaExpr support.
     * Added LambdaInvocation support.
     * Added OnceExpr support.
     *
     * @param expr The expression to analyze
     * @return AnalysisResult indicating whether the expression is idempotent
     */
    fun analyze(expr: Expression): AnalysisResult {
        return when (expr) {
            // Literals are always idempotent
            is NumberLiteral -> AnalysisResult.IDEMPOTENT
            is StringLiteral -> AnalysisResult.IDEMPOTENT

            // Variable references are idempotent (just reading a value)
            is VariableRef -> AnalysisResult.IDEMPOTENT

            // Current note reference is idempotent (just a reference)
            is CurrentNoteRef -> AnalysisResult.IDEMPOTENT

            // Property access is idempotent (reading a property)
            is PropertyAccess -> analyze(expr.target)

            // Pattern expressions are idempotent (they're just values)
            is PatternExpr -> AnalysisResult.IDEMPOTENT

            // Lambda expressions - analyze the body for idempotency
            is LambdaExpr -> analyze(expr.body)

            // Lambda invocations - analyze lambda body and arguments
            is LambdaInvocation -> analyzeLambdaInvocation(expr)

            // Once expressions are always idempotent (result is cached)
            // Even if the body is non-idempotent, it only runs once
            is OnceExpr -> AnalysisResult.IDEMPOTENT

            // Refresh expressions are idempotent (same time = same result)
            // The time-based re-evaluation doesn't affect idempotency
            is RefreshExpr -> AnalysisResult.IDEMPOTENT

            // Function calls - check if the function is non-idempotent
            is CallExpr -> analyzeCallExpr(expr)

            // Method calls - check if the method is non-idempotent
            is MethodCall -> analyzeMethodCall(expr)

            // Assignments - check what's being assigned
            is Assignment -> analyzeAssignment(expr)

            // Statement lists - non-idempotent if any statement is
            is StatementList -> analyzeStatementList(expr)
        }
    }

    private fun analyzeLambdaInvocation(expr: LambdaInvocation): AnalysisResult {
        // Check the lambda body
        val lambdaResult = analyze(expr.lambda.body)
        if (!lambdaResult.isIdempotent) {
            return lambdaResult
        }

        // Check arguments
        for (arg in expr.args) {
            val argResult = analyze(arg)
            if (!argResult.isIdempotent) {
                return argResult
            }
        }
        for (namedArg in expr.namedArgs) {
            val argResult = analyze(namedArg.value)
            if (!argResult.isIdempotent) {
                return argResult
            }
        }

        return AnalysisResult.IDEMPOTENT
    }

    private fun analyzeCallExpr(expr: CallExpr): AnalysisResult {
        // Check if the function itself is non-idempotent
        if (expr.name in NON_IDEMPOTENT_FUNCTIONS) {
            return AnalysisResult.nonIdempotent(
                "${expr.name}() creates new data and requires an explicit trigger. " +
                "Wrap in button() or schedule() to execute."
            )
        }

        // button() and schedule() are wrapper functions that make non-idempotent
        // actions safe. They are idempotent themselves (creating the UI element)
        // and we don't analyze their action argument (the second positional arg).
        //.
        if (expr.name in ACTION_WRAPPER_FUNCTIONS) {
            // Only analyze the first argument (label for button, frequency for schedule)
            // Skip the second argument (the action lambda) since it's deferred
            val firstArg = expr.args.getOrNull(0)
            if (firstArg != null) {
                val firstResult = analyze(firstArg)
                if (!firstResult.isIdempotent) {
                    return firstResult
                }
            }
            // Don't analyze the action argument - it's intentionally deferred
            return AnalysisResult.IDEMPOTENT
        }

        // Check arguments for non-idempotency
        for (arg in expr.args) {
            val argResult = analyze(arg)
            if (!argResult.isIdempotent) {
                return argResult
            }
        }
        for (namedArg in expr.namedArgs) {
            val argResult = analyze(namedArg.value)
            if (!argResult.isIdempotent) {
                return argResult
            }
        }

        return AnalysisResult.IDEMPOTENT
    }

    private fun analyzeMethodCall(expr: MethodCall): AnalysisResult {
        // Check if the method is non-idempotent
        if (expr.methodName in NON_IDEMPOTENT_METHODS) {
            return AnalysisResult.nonIdempotent(
                ".${expr.methodName}() modifies data and requires an explicit trigger. " +
                "Wrap in button() or schedule() to execute."
            )
        }

        // Check target and arguments
        val targetResult = analyze(expr.target)
        if (!targetResult.isIdempotent) {
            return targetResult
        }

        for (arg in expr.args) {
            val argResult = analyze(arg)
            if (!argResult.isIdempotent) {
                return argResult
            }
        }
        for (namedArg in expr.namedArgs) {
            val argResult = analyze(namedArg.value)
            if (!argResult.isIdempotent) {
                return argResult
            }
        }

        return AnalysisResult.IDEMPOTENT
    }

    private fun analyzeAssignment(expr: Assignment): AnalysisResult {
        // Property assignments to idempotent properties are allowed
        // Example: {.path: "foo"} or {.name: "bar"}
        if (expr.target is PropertyAccess) {
            val propAccess = expr.target
            if (propAccess.property in IDEMPOTENT_PROPERTIES) {
                // Property assignment is idempotent, but check the value
                return analyze(expr.value)
            }
            // Non-idempotent property assignment (if we add more properties later)
            // For now, only path and name exist and are idempotent
        }

        // Variable assignments - check if the value is idempotent
        // Example: {x: new(path: "foo")} - non-idempotent because of new()
        return analyze(expr.value)
    }

    private fun analyzeStatementList(expr: StatementList): AnalysisResult {
        // A statement list is non-idempotent if ANY statement is non-idempotent
        for (statement in expr.statements) {
            val result = analyze(statement)
            if (!result.isIdempotent) {
                return result
            }
        }
        return AnalysisResult.IDEMPOTENT
    }

    /**
     * Check if an expression contains unwrapped mutations.
     *
     * Mutations (property assignments like .name: "x" or .path: "y") must be
     * wrapped in once{...} to prevent unintended re-execution when cache becomes
     * stale due to user edits. Without once{}, a mutation like {.root.name: "foo"}
     * would overwrite user edits to the note's first line.
     *
     * @param expr The top-level expression to check
     * @return AnalysisResult - non-idempotent with error message if unwrapped mutation found
     */
    fun checkUnwrappedMutations(expr: Expression): AnalysisResult {
        return when (expr) {
            // OnceExpr wraps mutations safely - don't check inside
            is OnceExpr -> AnalysisResult.IDEMPOTENT

            // Assignment to a note property requires once{} wrapper
            is Assignment -> {
                if (expr.target is PropertyAccess) {
                    val propAccess = expr.target
                    if (propAccess.property in IDEMPOTENT_PROPERTIES) {
                        val targetPath = formatPropertyPath(propAccess)
                        return AnalysisResult.nonIdempotent(
                            "Property assignment $targetPath: requires once{} wrapper. " +
                            "Use: once{${formatAssignment(expr)}} to prevent unintended re-execution."
                        )
                    }
                }
                // Check value for nested mutations
                checkUnwrappedMutations(expr.value)
            }

            // StatementList - check each statement
            is StatementList -> {
                for (statement in expr.statements) {
                    val result = checkUnwrappedMutations(statement)
                    if (!result.isIdempotent) {
                        return result
                    }
                }
                AnalysisResult.IDEMPOTENT
            }

            // RefreshExpr - check inside
            is RefreshExpr -> checkUnwrappedMutations(expr.body)

            // Other expressions - no unwrapped mutations
            else -> AnalysisResult.IDEMPOTENT
        }
    }

    /**
     * Format a property access path for error message (e.g., ".root.name" or ".up.path").
     */
    private fun formatPropertyPath(expr: PropertyAccess): String {
        val prefix = when (val t = expr.target) {
            is CurrentNoteRef -> "."
            is PropertyAccess -> formatPropertyPath(t) + "."
            is MethodCall -> formatMethodCall(t) + "."
            else -> "..."
        }
        return prefix + expr.property
    }

    /**
     * Format a method call for path building (e.g., ".up(2)").
     */
    private fun formatMethodCall(expr: MethodCall): String {
        val prefix = when (val t = expr.target) {
            is CurrentNoteRef -> "."
            is PropertyAccess -> formatPropertyPath(t) + "."
            is MethodCall -> formatMethodCall(t) + "."
            else -> "..."
        }
        val args = if (expr.args.isEmpty()) "" else expr.args.joinToString(", ") { formatValue(it) }
        return "$prefix${expr.methodName}($args)"
    }

    /**
     * Format a value expression for error message.
     */
    private fun formatValue(expr: Expression): String {
        return when (expr) {
            is StringLiteral -> "\"${expr.value}\""
            is NumberLiteral -> expr.value.toString()
            else -> "..."
        }
    }

    /**
     * Format an assignment expression for error message.
     */
    private fun formatAssignment(expr: Assignment): String {
        val target = when (val t = expr.target) {
            is PropertyAccess -> formatPropertyPath(t)
            else -> "..."
        }
        val value = formatValue(expr.value)
        return "$target: $value"
    }
}
