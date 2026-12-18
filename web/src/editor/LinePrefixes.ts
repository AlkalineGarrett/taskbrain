/**
 * Single source of truth for line prefix constants used in bullet lists and checkboxes.
 */

import { CANCELLED_GLYPH, CHECKED_GLYPH, IMPLIED_GLYPH, UNCHECKED_GLYPH } from '@/data/checkbox'

export const BULLET = '• '
// Task glyphs are defined once in data/checkbox.ts.
export const CHECKBOX_UNCHECKED = UNCHECKED_GLYPH + ' '
export const CHECKBOX_CHECKED = CHECKED_GLYPH + ' '
export const CHECKBOX_CANCELLED = CANCELLED_GLYPH + ' '
export const CHECKBOX_IMPLIED = IMPLIED_GLYPH + ' ' // implied-completion (parent-clear cascade); see docs/unified-schedule.md

export const ASTERISK_SPACE = '* '
export const BRACKETS_EMPTY = '[]'
export const BRACKETS_CHECKED = '[x]'
export const BRACKETS_CANCELLED = '[-]'

export const TAB = '\t'

// All display prefixes recognized as a line prefix (continuation on Enter,
// prefix stripping/replacement, clipboard). Cancelled and implied-complete are
// recognized here so editing such a line behaves like any other task line;
// continuation maps it back to unchecked (see the Enter handler in EditorController).
export const LINE_PREFIXES = [BULLET, CHECKBOX_UNCHECKED, CHECKBOX_CHECKED, CHECKBOX_CANCELLED, CHECKBOX_IMPLIED]

/** The four checkbox-family (task-line) prefixes, in no particular order. */
export const CHECKBOX_PREFIXES = [CHECKBOX_UNCHECKED, CHECKBOX_CHECKED, CHECKBOX_CANCELLED, CHECKBOX_IMPLIED]

/**
 * Typed source-prefix trigger → display glyph (each trigger includes its trailing
 * space). Drives `convertSourcePrefix`. Adding a new typed form (e.g. `[-] `→`⊘ `)
 * is a single entry here rather than another if-branch.
 */
export const SOURCE_PREFIX_TO_GLYPH: ReadonlyArray<readonly [string, string]> = [
  [ASTERISK_SPACE, BULLET],
  [`${BRACKETS_CHECKED} `, CHECKBOX_CHECKED],
  [`${BRACKETS_EMPTY} `, CHECKBOX_UNCHECKED],
]

/**
 * Demote a checked/cancelled/implied-complete prefix (or a full line's text) to
 * unchecked — used on Enter-continuation and split so a new or emptied line is
 * never left closed. A no-op on unchecked/bullet/plain strings.
 */
export function demoteToUnchecked(s: string): string {
  return s
    .replace(CHECKBOX_CHECKED, CHECKBOX_UNCHECKED)
    .replace(CHECKBOX_CANCELLED, CHECKBOX_UNCHECKED)
    .replace(CHECKBOX_IMPLIED, CHECKBOX_UNCHECKED)
}

/**
 * [prefix] as displayed with render-only [markers] (⧖ future, ↺ recurring): after the glyph, before
 * its trailing space ("☐ " + "⧖" → "☐⧖ "), so glyphs stay aligned with unmarked lines.
 * Android mirror: LinePrefixes.withMarkers.
 */
export function withMarkers(prefix: string, markers: string): string {
  if (!markers) return prefix
  const at = prefix.endsWith(' ') ? prefix.length - 1 : prefix.length
  return prefix.slice(0, at) + markers + prefix.slice(at)
}

export function getPrefix(lineContent: string): string | null {
  const trimmed = lineContent.replace(/^\t+/, '')
  return LINE_PREFIXES.find((p) => trimmed.startsWith(p)) ?? null
}

export function hasBullet(lineContent: string): boolean {
  return lineContent.replace(/^\t+/, '').startsWith(BULLET)
}

export function hasCheckbox(lineContent: string): boolean {
  const trimmed = lineContent.replace(/^\t+/, '')
  return CHECKBOX_PREFIXES.some((p) => trimmed.startsWith(p))
}

export function hasAnyPrefix(lineContent: string): boolean {
  return getPrefix(lineContent) != null
}

export function removePrefix(lineContent: string): string {
  const indentation = lineContent.match(/^\t*/)?.[0] ?? ''
  const afterIndent = lineContent.slice(indentation.length)
  const prefix = LINE_PREFIXES.find((p) => afterIndent.startsWith(p))
  if (!prefix) return lineContent
  return indentation + afterIndent.slice(prefix.length)
}

export function addPrefix(lineContent: string, prefix: string): string {
  const indentation = lineContent.match(/^\t*/)?.[0] ?? ''
  const afterIndent = lineContent.slice(indentation.length)
  const existingPrefix = LINE_PREFIXES.find((p) => afterIndent.startsWith(p))
  if (existingPrefix) {
    return indentation + prefix + afterIndent.slice(existingPrefix.length)
  }
  return indentation + prefix + afterIndent
}
