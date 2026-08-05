package org.alkaline.taskbrain.ui.currentnote

/**
 * Test-only convenience: split [text] on `\n` and seed the editor with the
 * resulting lines, all with empty branchIds and a flat (all-root) structure.
 *
 * Replaces the deprecated `EditorState.updateFromText`. Use this only when the
 * test doesn't care about structure or noteId reconciliation. Phase 6: for tests
 * that need outline depth, seed structure explicitly — the text stored here is
 * verbatim (depth no longer comes from tabs in the text).
 */
internal fun EditorState.initFromText(text: String) {
    initFromNoteLines(
        text.split("\n").map { it to emptyList<String>() },
        preserveCursor = false,
    )
}

/**
 * Phase 6 structure-seeding variant of [initFromText]: the fixture text carries
 * leading tabs for readability; this seeds a head branchId per line, derives each
 * line's positional parent from its tab depth, and stores tab-free text — the
 * translation the real load path performs. Use in move / indent / block tests
 * where outline depth is the thing under test.
 */
internal fun EditorState.initFromTabbedText(text: String) {
    val raw = text.split("\n")
    val depths = raw.map { tabDepth(it) }
    val seedLines = raw.mapIndexed { i, t -> LineState(t, t.length, listOf("seed$i")) }
    val parents = deriveParentsFromDepths(seedLines, depths)
    initFromNoteLines(
        raw.mapIndexed { i, t -> t.trimStart('\t') to listOf("seed$i") },
        preserveCursor = false,
        parentBranchIds = parents,
    )
}
