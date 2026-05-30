import { useCallback } from 'react'
import { useNavigate } from 'react-router-dom'
import { noteStore } from '@/data/NoteStore'
import { InvalidNavigationTargetError, resolveNavigationTarget } from '@/data/NavigationTarget'

/**
 * Returns a stable function that navigates to a note by id, scrolling to
 * the line that owns the id when the target lives inside a larger
 * top-level note. Backed by react-router; the editor screen reads the
 * `target` query param once after load and scrolls.
 *
 * On broken references (missing / soft-deleted target or root) the
 * error surfaces via `window.alert` rather than silently no-oping —
 * navigation is a user-initiated action and a silent no-op looks like a
 * broken UI.
 */
export function useNavigateToNote(): (targetBranchId: string) => void {
  const navigate = useNavigate()
  return useCallback(
    (targetBranchId: string) => {
      try {
        const { rootId, targetId } = resolveNavigationTarget(
          targetBranchId,
          (id) => noteStore.getBranch(id),
        )
        const path = rootId === targetId
          ? `/note/${rootId}`
          : `/note/${rootId}?target=${encodeURIComponent(targetId)}`
        navigate(path)
      } catch (e) {
        if (e instanceof InvalidNavigationTargetError) {
          window.alert(e.message)
          return
        }
        throw e
      }
    },
    [navigate],
  )
}
