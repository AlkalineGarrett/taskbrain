# Note Types Rename Rationale

## Why we did this rename

The original `Note` type was used for both the Firestore record and the user-facing reconstructed projection. The same field `Note.content` meant different things in each context (a single line vs. the full multi-line content). The same id was called `noteId` whether it identified "a whole user-visible note" or "any tree node." This conflation hid a content-drop regression (commit 581c5a1) that took two debugging sessions to fully diagnose, and only after explicit content-shape comparison tests pinned the asymmetry. The rename surfaces the distinction in type names, field names, and identity-naming conventions so the next author can't accidentally cross the layers.

The post-mortem for 581c5a1 is the canonical case study; any future change that touches `NoteStore.branches` / `NoteStore.notes` / `InlineEditSession` should be evaluated against the anti-pattern list above before landing.
