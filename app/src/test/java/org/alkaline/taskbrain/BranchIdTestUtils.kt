package org.alkaline.taskbrain

/**
 * Test helper: recognise a freshly-allocated branch id.
 *
 * Post-sentinel-removal, a new/split/pasted line gets a real Firestore-style id
 * from `BranchId.allocate` (20 chars from a 62-symbol alphabet) rather than an
 * `@origin_` placeholder. Test fixtures use short, readable ids ("a", "root",
 * "orig_id"), so this shape check cleanly distinguishes a freshly-minted id from
 * a fixture id — the modern replacement for the old `BranchIdSentinel.isSentinel`.
 */
private val ALLOCATED_ID = Regex("^[A-Za-z0-9]{20}$")

fun isAllocatedBranchId(id: String?): Boolean = id != null && ALLOCATED_ID.matches(id)
