# Earlier optimistic-save description

## Optimistic save flow (precise)

The path that puts `Note.text` ahead of `Note.lines`:

1. User edits in `InlineEditSession.editorState`. `editorState.text` is the joined editor lines.
2. `saveAll` (or `persistCurrentNote`) starts: `_saveStatus.value = Saving`.
3. Optimistic write: `noteStore.updateNoteText(noteId, editorState.text)` — only `notes` mutates, `branches` untouched.
4. `repository.saveNote(noteId, trackedLines, …)` runs. Builds a `SavePlan`, writes `NoteBranch` ops to Firestore.
5. On success: `session.markSaved()` sets `savedBaseline = editorState.text`. `_saveStatus.value = Saved`.
6. Firestore listener delivers echoes for the new/changed `NoteBranch`es. `branches` mutates. Reconstruction runs. `notes[…].text` is rebuilt from the now-current `branches` — converging with the optimistic value written in step 3.

Between step 3 and step 6, `notes[…].text` is "ahead" of `branches`. Any code comparing the two will see them disagree. That's why the comparison anchor for session sync is `notes[…].text` (or the directive's view of it), never `branches[…].selfLine`.
