package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.structuralSignature
import org.alkaline.taskbrain.data.structuralTabbedTexts
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils

/**
 * Whether [loaded] differs from what [editor] shows, so the editor must reload. Compared
 * structurally (tab-free text + parent) and in band order, since a live band reorder permutes the
 * editor's lines without changing content. The editor's own save echo must compare equal: a
 * reload rebuilds the lines and drops focus (local-first, CLAUDE.md). Band order needs depth, which
 * comes from the loaded lines' structure — the save payload carries no tabs.
 */
internal fun loadedDiffersFromEditor(loaded: List<NoteLine>, editor: EditorState): Boolean =
    !CompletedLineUtils.sameInBandOrderBy(
        loaded.structuralTabbedTexts(), loaded.structuralSignature(),
        CompletedLineUtils.toTabIndentedTexts(editor.lines), editor.structuralSignature(),
    )
