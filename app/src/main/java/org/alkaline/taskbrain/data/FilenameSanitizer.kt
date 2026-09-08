package org.alkaline.taskbrain.data

private val UNSAFE_FILENAME_CHARS = Regex("[^A-Za-z0-9_-]")

/**
 * Replace characters unsafe for a filename with `_`.
 */
fun sanitizeForFilename(id: String): String = id.replace(UNSAFE_FILENAME_CHARS, "_")
