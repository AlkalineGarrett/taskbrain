import { useState, useCallback, useEffect, useMemo, useRef } from 'react'
import type { NoteBranch } from '@/data/Note'
import type { NoteOperations } from '@/dsl/runtime/NoteOperations'
import type { NoteMutation } from '@/dsl/runtime/NoteMutation'
import type { EditorState } from '@/editor/EditorState'
import type { DirectiveResult } from '@/dsl/directives/DirectiveResult'
import { findDirectives, onceAwareKey } from '@/dsl/directives/DirectiveFinder'
import { executeDirectiveWithMutations } from '@/dsl/directives/DirectiveExecutor'
import { CachedDirectiveExecutor } from '@/dsl/cache/CachedDirectiveExecutor'
import { PersistableOnceCache } from '@/dsl/runtime/PersistableOnceCache'
import { noteStore } from '@/data/NoteStore'

interface UseDirectivesOptions {
  /** The noteId of the currently loaded note (null until loaded). */
  noteId: string | null
  /** The editor state — content is read via editorState.text. */
  editorState: EditorState
  notes: NoteBranch[]
  currentNote: NoteBranch | null
  noteOperations?: NoteOperations
}

/**
 * Directive results computed synchronously as a derived value of the current state.
 * No effects, no races — results update in the same render as their inputs.
 *
 * Results are keyed by directiveHash(sourceText). The same directive appearing
 * multiple times in one note shares a single result entry.
 */
export function useDirectives({ noteId, editorState, notes, currentNote, noteOperations }: UseDirectivesOptions) {
  // Bump this to force recomputation (e.g., after clearing the cache).
  const [generation, setGeneration] = useState(0)

  const cachedExecutor = useMemo(() => new CachedDirectiveExecutor(), [])

  // Keep refs so the NoteStore change listener can read current values
  // without being a useMemo dependency that triggers full recomputation.
  const notesRef = useRef(notes)
  notesRef.current = notes
  const currentNoteRef = useRef(currentNote)
  currentNoteRef.current = currentNote

  // Two invalidation mechanisms work together on external changes:
  // - invalidateForChangedNotes: eagerly clears cache entries for the changed notes
  // - generation bump: forces useMemo to re-run, where StalenessChecker detects
  //   cross-note staleness (e.g., note A's [view B] is stale because B changed).
  // The generation bump MUST be unconditional — per-note clearing only handles
  // direct entries; cross-note dependencies rely on staleness checks at lookup time.
  useEffect(() => {
    return noteStore.subscribeChangedNoteIds((changedIds) => {
      cachedExecutor.invalidateForChangedNotes(changedIds)
      setGeneration((g) => g + 1)
    })
  }, [cachedExecutor])

  // Compute directive results synchronously during render.
  // Cache hits return instantly; misses execute and cache for next time.
  // noteId here is loadedNoteId — it only changes after the editor has been populated,
  // guaranteeing editorState.text reflects the correct note.
  const { results, mutations, pendingOnceCacheEntries } = useMemo(() => {
    const empty = { results: new Map<string, DirectiveResult>(), mutations: [] as NoteMutation[], pendingOnceCacheEntries: null as Record<string, Record<string, unknown>> | null }
    if (!noteId || notesRef.current.length === 0) return empty

    const content = editorState.text
    if (!content) return empty

    const currentNote = currentNoteRef.current
    const onceCache = currentNote ? new PersistableOnceCache(currentNote.onceCache ?? {}) : undefined
    const hashResults = new Map<string, DirectiveResult>()
    const allMutations: NoteMutation[] = []
    const lines = content.split('\n')

    for (let lineIndex = 0; lineIndex < lines.length; lineIndex++) {
      const lineNoteId = editorState.lines[lineIndex]?.branchIds[0]
      for (const directive of findDirectives(lines[lineIndex]!)) {
        const isOnceDirective = directive.sourceText.includes('once[')
        const key = onceAwareKey(directive.sourceText, lineNoteId)
        if (hashResults.has(key)) continue

        if (isOnceDirective && onceCache) {
          // Once-directives bypass CachedDirectiveExecutor — PersistableOnceCache provides caching
          const { result, mutations: directiveMutations } = executeDirectiveWithMutations(
            directive.sourceText, notesRef.current, currentNote ?? null, noteOperations,
            [], onceCache, lineNoteId,
          )
          hashResults.set(key, result)
          allMutations.push(...directiveMutations)
        } else {
          const { result, mutations: directiveMutations } = cachedExecutor.execute(
            directive.sourceText, notesRef.current, currentNote ?? null, noteOperations,
          )
          hashResults.set(key, result)
          allMutations.push(...directiveMutations)
        }
      }
    }

    // Stage new once cache entries — persisted when the caller saves (not during render,
    // which would trigger a Firestore snapshot and potentially cause editor state loss).
    const staged = onceCache?.hasNewEntries() ? onceCache.newEntries() : null

    return { results: hashResults, mutations: allMutations, pendingOnceCacheEntries: staged }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [noteId, noteOperations, cachedExecutor, generation])

  /**
   * Invalidate the cache and recompute all directives on next render.
   * Call after saves, edits, or any operation that changes directive inputs.
   */
  const invalidateAndRecompute = useCallback(() => {
    cachedExecutor.clearAll()
    setGeneration((g) => g + 1)
  }, [cachedExecutor])

  /**
   * Refresh a single directive (clears its cache entry and recomputes).
   */
  const refreshDirective = useCallback(
    (_key: string, _sourceText: string) => {
      invalidateAndRecompute()
    },
    [invalidateAndRecompute],
  )

  return {
    results,
    mutations,
    pendingOnceCacheEntries,
    invalidateAndRecompute,
    refreshDirective,
  }
}
