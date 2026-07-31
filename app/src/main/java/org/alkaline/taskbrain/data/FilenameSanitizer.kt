package org.alkaline.taskbrain.data

private val UNSAFE_FILENAME_CHARS = Regex("[^A-Za-z0-9_-]")

/**
 * Replace characters unsafe for a filename with `_`. Firestore ids and uids are
 * alphanumeric, but this guards against path escapes for anything used to build
 * a file path (per-user cache dirs, per-note files, etc.).
 */
fun sanitizeForFilename(id: String): String = id.replace(UNSAFE_FILENAME_CHARS, "_")
