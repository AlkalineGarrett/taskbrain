import { describe, it, expect } from 'vitest'
import { resolveBranchIds } from '../../editor/resolveBranchIds'
import { isSentinelBranchId, originOfSentinel } from '../../data/BranchIdSentinel'

describe('resolveBranchIds', () => {
  it('passes through unique branchIds unchanged', () => {
    const result = resolveBranchIds(
      ['Line A', 'Line B', 'Line C'],
      [['id1'], ['id2'], ['id3']],
    )
    expect(result[0]!.branchId).toBe('id1')
    expect(result[1]!.branchId).toBe('id2')
    expect(result[2]!.branchId).toBe('id3')
  })

  it('gives a fresh split sentinel to lines without branchIds', () => {
    const result = resolveBranchIds(
      ['Line A', 'New line', 'Line C'],
      [['id1'], [], ['id3']],
    )
    expect(result[0]!.branchId).toBe('id1')
    expect(isSentinelBranchId(result[1]!.branchId)).toBe(true)
    expect(originOfSentinel(result[1]!.branchId)).toBe('split')
    expect(result[2]!.branchId).toBe('id3')
  })

  it('resolves duplicate branchIds by longest content (loser becomes split sentinel)', () => {
    const result = resolveBranchIds(
      ['He', 'Hello World'],
      [['id1'], ['id1']],
    )
    expect(isSentinelBranchId(result[0]!.branchId)).toBe(true)
    expect(originOfSentinel(result[0]!.branchId)).toBe('split')
    expect(result[1]!.branchId).toBe('id1')
  })

  it('excludes prefix when computing content length', () => {
    const result = resolveBranchIds(
      ['\tShort', 'Much longer content here'],
      [['id1'], ['id1']],
    )
    // "\tShort" content = "Short" (5 chars)
    // "Much longer content here" content = 24 chars
    expect(isSentinelBranchId(result[0]!.branchId)).toBe(true)
    expect(result[1]!.branchId).toBe('id1')
  })

  it('uses first (primary) noteId from merges', () => {
    const result = resolveBranchIds(
      ['Merged content'],
      [['idA', 'idB']],
    )
    expect(result[0]!.branchId).toBe('idA')
  })

  it('deduplicates when merged primary appears on multiple lines', () => {
    const result = resolveBranchIds(
      ['Long merged content', 'Short'],
      [['idA', 'idB'], ['idA']],
    )
    expect(result[0]!.branchId).toBe('idA')
    expect(isSentinelBranchId(result[1]!.branchId)).toBe(true)
  })

  it('returns empty for empty inputs', () => {
    const result = resolveBranchIds([], [])
    expect(result).toHaveLength(0)
  })

  it('handles lineBranchIds shorter than contentLines', () => {
    const result = resolveBranchIds(
      ['Line A', 'Line B', 'Line C'],
      [['id1']],
    )
    expect(result[0]!.branchId).toBe('id1')
    expect(isSentinelBranchId(result[1]!.branchId)).toBe(true)
    expect(isSentinelBranchId(result[2]!.branchId)).toBe(true)
  })

  it('preserves content in output', () => {
    const result = resolveBranchIds(
      ['\t- Item 1', 'Plain text'],
      [['id1'], ['id2']],
    )
    expect(result[0]!.content).toBe('\t- Item 1')
    expect(result[1]!.content).toBe('Plain text')
  })

  it('preserves branchIds through indentation changes', () => {
    // This is the key bug fix: indenting a line changes its text but
    // the editor preserves the noteId. The save should use the editor's
    // branchIds, not re-match by content.
    const result = resolveBranchIds(
      ['\t☐ Todo 2'],  // indented version
      [['id1']],        // noteId preserved by editor
    )
    expect(result[0]!.branchId).toBe('id1')
  })
})
