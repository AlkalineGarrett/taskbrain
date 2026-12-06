import { randomUuid } from '../data/Uuid'
import * as LP from './LinePrefixes'

/**
 * Represents the state of a single line in the editor.
 * Handles prefix extraction, cursor position, and line operations.
 */
export class LineState {
  text: string
  cursorPosition: number
  branchIds: string[]
  /**
   * Content lengths per branchId, in text order (not branchId order).
   * When lines merge, records how many content characters each branchId contributed.
   * Used by splitBranchIds to distribute branchIds to the correct halves when a line is re-split.
   * Empty when not applicable (single branchId, loaded from server, etc.).
   */
  branchIdContentLengths: number[] = []
  /**
   * Structural parent pointer : the branchId of this line's immediate
   * hierarchical parent, or null for a top-level line (direct child of the
   * note root). Source of truth for outline depth — replaces leading tabs in
   * `text`. Render computes depth by walking this chain; save reads it directly.
   */
  parentBranchId: string | null = null
  /** Stable temporary ID for directive key generation before a Firestore branchId is assigned. */
  readonly tempId: string

  constructor(
    text: string,
    cursorPosition?: number,
    branchIds: string[] = [],
  ) {
    this.text = text
    this.cursorPosition = clamp(cursorPosition ?? text.length, 0, text.length)
    this.branchIds = branchIds
    this.tempId = randomUuid()
  }

  /** The effective ID for directive keys: branchId if available, otherwise tempId. */
  get effectiveId(): string {
    return this.branchIds[0] ?? this.tempId
  }

  get prefix(): string {
    return extractPrefix(this.text)
  }

  get content(): string {
    const p = this.prefix
    return p.length < this.text.length ? this.text.substring(p.length) : ''
  }

  get contentCursorPosition(): number {
    return clamp(this.cursorPosition - this.prefix.length, 0, this.content.length)
  }

  updateContent(newContent: string, newContentCursor: number): void {
    this.updateFull(this.prefix + newContent, this.prefix.length + clamp(newContentCursor, 0, newContent.length))
  }

  /**
   * Merge history (`branchIdContentLengths`) describes the current text, so it is dropped only
   * when the text changes. Cursor-only calls keep it; otherwise a cursor move followed by a
   * split gives the absorbed line a fresh id and loses its doc.
   */
  updateFull(newText: string, newCursor: number): void {
    if (newText !== this.text) this.branchIdContentLengths = []
    this.text = newText
    this.cursorPosition = clamp(newCursor, 0, newText.length)
  }

  toggleBullet(): void {
    const tabCount = this.text.match(/^\t*/)?.[0].length ?? 0
    const tabs = this.text.substring(0, tabCount)
    const afterTabs = this.text.substring(tabCount)

    let newAfterTabs: string
    let cursorDelta: number

    if (afterTabs.startsWith(LP.BULLET)) {
      newAfterTabs = afterTabs.substring(LP.BULLET.length)
      cursorDelta = -LP.BULLET.length
    } else if (afterTabs.startsWith(LP.CHECKBOX_UNCHECKED)) {
      newAfterTabs = LP.BULLET + afterTabs.substring(LP.CHECKBOX_UNCHECKED.length)
      cursorDelta = LP.BULLET.length - LP.CHECKBOX_UNCHECKED.length
    } else if (afterTabs.startsWith(LP.CHECKBOX_CHECKED)) {
      newAfterTabs = LP.BULLET + afterTabs.substring(LP.CHECKBOX_CHECKED.length)
      cursorDelta = LP.BULLET.length - LP.CHECKBOX_CHECKED.length
    } else if (afterTabs.startsWith(LP.CHECKBOX_CANCELLED)) {
      newAfterTabs = LP.BULLET + afterTabs.substring(LP.CHECKBOX_CANCELLED.length)
      cursorDelta = LP.BULLET.length - LP.CHECKBOX_CANCELLED.length
    } else if (afterTabs.startsWith(LP.CHECKBOX_IMPLIED)) {
      newAfterTabs = LP.BULLET + afterTabs.substring(LP.CHECKBOX_IMPLIED.length)
      cursorDelta = LP.BULLET.length - LP.CHECKBOX_IMPLIED.length
    } else {
      newAfterTabs = LP.BULLET + afterTabs
      cursorDelta = LP.BULLET.length
    }

    this.text = tabs + newAfterTabs
    this.cursorPosition = clamp(this.cursorPosition + cursorDelta, 0, this.text.length)
  }

  toggleCheckbox(): void {
    const tabCount = this.text.match(/^\t*/)?.[0].length ?? 0
    const tabs = this.text.substring(0, tabCount)
    const afterTabs = this.text.substring(tabCount)

    let newAfterTabs: string
    let cursorDelta: number

    if (afterTabs.startsWith(LP.CHECKBOX_UNCHECKED)) {
      newAfterTabs = LP.CHECKBOX_CHECKED + afterTabs.substring(LP.CHECKBOX_UNCHECKED.length)
      cursorDelta = 0
    } else if (afterTabs.startsWith(LP.CHECKBOX_CHECKED)) {
      newAfterTabs = afterTabs.substring(LP.CHECKBOX_CHECKED.length)
      cursorDelta = -LP.CHECKBOX_CHECKED.length
    } else if (afterTabs.startsWith(LP.CHECKBOX_CANCELLED)) {
      // A cancelled task is a checkbox-family state; the checkbox button
      // reactivates it to unchecked (matches tap-on-cancelled) rather than
      // prepending a second prefix.
      newAfterTabs = LP.CHECKBOX_UNCHECKED + afterTabs.substring(LP.CHECKBOX_CANCELLED.length)
      cursorDelta = LP.CHECKBOX_UNCHECKED.length - LP.CHECKBOX_CANCELLED.length
    } else if (afterTabs.startsWith(LP.CHECKBOX_IMPLIED)) {
      // Implied-complete behaves like cancelled here: reactivate to unchecked.
      newAfterTabs = LP.CHECKBOX_UNCHECKED + afterTabs.substring(LP.CHECKBOX_IMPLIED.length)
      cursorDelta = LP.CHECKBOX_UNCHECKED.length - LP.CHECKBOX_IMPLIED.length
    } else if (afterTabs.startsWith(LP.BULLET)) {
      newAfterTabs = LP.CHECKBOX_UNCHECKED + afterTabs.substring(LP.BULLET.length)
      cursorDelta = LP.CHECKBOX_UNCHECKED.length - LP.BULLET.length
    } else {
      newAfterTabs = LP.CHECKBOX_UNCHECKED + afterTabs
      cursorDelta = LP.CHECKBOX_UNCHECKED.length
    }

    this.text = tabs + newAfterTabs
    this.cursorPosition = clamp(this.cursorPosition + cursorDelta, 0, this.text.length)
  }

  toggleCheckboxState(): void {
    const tabCount = this.text.match(/^\t*/)?.[0].length ?? 0
    const tabs = this.text.substring(0, tabCount)
    const afterTabs = this.text.substring(tabCount)

    if (afterTabs.startsWith(LP.CHECKBOX_UNCHECKED)) {
      this.text = tabs + LP.CHECKBOX_CHECKED + afterTabs.substring(LP.CHECKBOX_UNCHECKED.length)
    } else if (afterTabs.startsWith(LP.CHECKBOX_CHECKED)) {
      this.text = tabs + LP.CHECKBOX_UNCHECKED + afterTabs.substring(LP.CHECKBOX_CHECKED.length)
    } else if (afterTabs.startsWith(LP.CHECKBOX_CANCELLED)) {
      // Tapping a cancelled or implied-complete task reactivates it to unchecked (D3).
      this.text = tabs + LP.CHECKBOX_UNCHECKED + afterTabs.substring(LP.CHECKBOX_CANCELLED.length)
    } else if (afterTabs.startsWith(LP.CHECKBOX_IMPLIED)) {
      this.text = tabs + LP.CHECKBOX_UNCHECKED + afterTabs.substring(LP.CHECKBOX_IMPLIED.length)
    }
    // Cursor position doesn't change since checkbox length is the same
  }

  /**
   * Replaces this line's checkbox-family prefix with `target` (one of the
   * CHECKBOX_* prefixes). No-op if the line is not a task line. Cursor is
   * unchanged because all checkbox prefixes are the same length.
   */
  private setCheckboxPrefix(target: string): void {
    const tabCount = this.text.match(/^\t*/)?.[0].length ?? 0
    const tabs = this.text.substring(0, tabCount)
    const afterTabs = this.text.substring(tabCount)
    const existing = LP.CHECKBOX_PREFIXES.find((p) => afterTabs.startsWith(p))
    if (existing == null) return
    this.text = tabs + target + afterTabs.substring(existing.length)
  }

  /** Forces this task line to checked or unchecked, overriding a cancelled state. */
  setCheckedState(checked: boolean): void {
    this.setCheckboxPrefix(checked ? LP.CHECKBOX_CHECKED : LP.CHECKBOX_UNCHECKED)
  }

  /** Marks this task line cancelled. No-op on non-task lines. */
  setCancelled(): void {
    this.setCheckboxPrefix(LP.CHECKBOX_CANCELLED)
  }

  /** Marks this task line implied-complete (`▣`) — the parent-clear cascade. No-op on non-task lines. */
  setImplied(): void {
    this.setCheckboxPrefix(LP.CHECKBOX_IMPLIED)
  }
}

export function extractPrefix(line: string): string {
  let position = 0
  while (position < line.length && line[position] === '\t') {
    position++
  }

  const afterTabs = position < line.length ? line.substring(position) : ''
  // Derive from the single prefix list so every display prefix (bullet, and all
  // checkbox states including cancelled) is recognized — no per-state hardcoding.
  const matched = LP.LINE_PREFIXES.find((p) => afterTabs.startsWith(p))
  const prefixEnd = matched ? position + matched.length : position

  return prefixEnd > 0 ? line.substring(0, prefixEnd) : ''
}

function clamp(value: number, min: number, max: number): number {
  return Math.max(min, Math.min(max, value))
}
