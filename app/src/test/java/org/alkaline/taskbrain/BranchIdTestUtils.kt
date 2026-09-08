package org.alkaline.taskbrain

/**
 * Test helper for Firestore-style auto-ID shape: 20 alphanumeric characters.
 * Generated IDs are real branch IDs; this shape check does not establish persistence.
 */
private val ALLOCATED_ID = Regex("^[A-Za-z0-9]{20}$")

fun isAllocatedBranchId(id: String?): Boolean = id != null && ALLOCATED_ID.matches(id)
