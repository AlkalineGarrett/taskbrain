import { useCallback, type ReactNode } from 'react'
import type { DirectiveResult } from '@/dsl/directives/DirectiveResult'
import { directiveResultDisplayError } from '@/dsl/directives/DirectiveResult'
import { segmentLine, isViewSegment } from '@/dsl/directives/DirectiveSegmenter'
import { findUrls } from '@/editor/LinkDetection'
import { useDirectiveEditing } from '@/editor/DirectiveEditingContext'
import { DirectiveChip } from './DirectiveChip'
import { DirectiveEditRow } from './DirectiveEditRow'
import styles from './DirectiveLineContent.module.css'

/**
 * Renders plain text, turning any http(s) URLs into anchors that open in a new
 * tab. `stopPropagation` on mousedown keeps a link click from focusing the line
 * (which would swap to the textarea and swallow the click) — clicking a link
 * opens it; clicking surrounding text still places the cursor. Links only render
 * on unfocused lines, so an editing line always shows plain, editable text.
 */
function renderTextWithLinks(text: string, keyPrefix: string): ReactNode {
  const urls = findUrls(text)
  if (urls.length === 0) return text

  const parts: ReactNode[] = []
  let cursor = 0
  urls.forEach((u, i) => {
    if (u.start > cursor) parts.push(text.slice(cursor, u.start))
    parts.push(
      <a
        key={`${keyPrefix}-url-${i}`}
        href={u.url}
        target="_blank"
        rel="noopener noreferrer"
        className={styles.urlLink}
        onMouseDown={(e) => e.stopPropagation()}
      >
        {u.url}
      </a>,
    )
    cursor = u.end
  })
  if (cursor < text.length) parts.push(text.slice(cursor))
  return parts
}

interface DirectiveLineContentProps {
  content: string
  lineId: string
  lineBranchId?: string
  results: Map<string, DirectiveResult>
  onDirectiveEdit?: (oldSourceText: string, newSourceText: string) => void
  onDirectiveRefresh?: (key: string, sourceText: string) => void
  onButtonClick?: (sourceText: string) => Promise<void> | void
  onLinkClick?: (noteId: string) => void
}

/**
 * Renders a line's content with directives shown as chips.
 * When a chip is clicked, it expands to show a DirectiveEditRow.
 */
export function DirectiveLineContent({
  content,
  lineId,
  lineBranchId,
  results,
  onDirectiveEdit,
  onDirectiveRefresh,
  onButtonClick,
  onLinkClick,
}: DirectiveLineContentProps) {
  const { editingKey, setEditingKey } = useDirectiveEditing()

  const segments = segmentLine(content, lineId, results, lineBranchId)

  const handleChipClick = useCallback((key: string) => {
    setEditingKey(editingKey === key ? null : key)
  }, [editingKey, setEditingKey])

  const handleConfirm = useCallback(
    (oldSourceText: string, newSourceText: string) => {
      onDirectiveEdit?.(oldSourceText, newSourceText)
      setEditingKey(null)
    },
    [onDirectiveEdit, setEditingKey],
  )

  const handleRefresh = useCallback(
    (key: string, sourceText: string) => {
      onDirectiveRefresh?.(key, sourceText)
    },
    [onDirectiveRefresh],
  )

  const handleCancel = useCallback(() => {
    setEditingKey(null)
  }, [setEditingKey])

  // Build the edit row (if editing) and determine whether it's a view directive
  const editSegment = editingKey
    ? segments.find((s) => s.kind === 'Directive' && s.key === editingKey) ?? null
    : null
  const editRow = editSegment?.kind === 'Directive' ? (
    <DirectiveEditRow
      initialSourceText={editSegment.sourceText}
      errorMessage={directiveResultDisplayError(editSegment.result)}
      onConfirm={(newText) => handleConfirm(editSegment.sourceText, newText)}
      onCancel={handleCancel}
      onRefresh={(text) => handleRefresh(editingKey!, text)}
    />
  ) : null
  const isEditingView = editSegment?.kind === 'Directive' && isViewSegment(editSegment)

  return (
    <div style={{ width: '100%' }}>
      {isEditingView && editRow}
      <div className={styles.lineContent}>
        {segments.map((segment, i) => {
          if (segment.kind === 'Text') {
            return (
              <span key={i} className={styles.textSegment}>
                {renderTextWithLinks(segment.content, `seg-${i}`)}
              </span>
            )
          }

          return (
            <DirectiveChip
              key={segment.key}
              sourceText={segment.sourceText}
              sourceRange={`${segment.rangeStart}:${segment.rangeEnd}`}
              result={segment.result}
              onClick={() => handleChipClick(segment.key)}
              onButtonClick={onButtonClick ? () => onButtonClick(segment.sourceText) : undefined}
              onLinkClick={onLinkClick}
            />
          )
        })}
      </div>
      {!isEditingView && editRow}
    </div>
  )
}
