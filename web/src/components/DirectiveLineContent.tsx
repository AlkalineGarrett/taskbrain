import { useCallback } from 'react'
import type { DirectiveResult } from '@/dsl/directives/DirectiveResult'
import { directiveResultDisplayError } from '@/dsl/directives/DirectiveResult'
import { segmentLine, isViewSegment } from '@/dsl/directives/DirectiveSegmenter'
import { useDirectiveEditing } from '@/editor/DirectiveEditingContext'
import { DirectiveChip } from './DirectiveChip'
import { DirectiveEditRow } from './DirectiveEditRow'
import styles from './DirectiveLineContent.module.css'

interface DirectiveLineContentProps {
  content: string
  lineId: string
  lineBranchId?: string
  results: Map<string, DirectiveResult>
  onDirectiveEdit?: (oldSourceText: string, newSourceText: string) => void
  onDirectiveRefresh?: (key: string, sourceText: string) => void
  onButtonClick?: (sourceText: string) => void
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
                {segment.content}
              </span>
            )
          }

          return (
            <DirectiveChip
              key={segment.key}
              sourceText={segment.sourceText}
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
