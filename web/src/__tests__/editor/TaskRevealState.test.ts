import { describe, expect, it } from 'vitest'
import { TaskRevealState } from '@/editor/TaskRevealState'

describe('reveal lifetime', () => {
  const ids = ['root', 'parent', 'child', 'peer']
  const texts = ['Note', '☐ Parent', '\t☐ Child', '☐ Peer']
  it('keeps the group revealed while typing and moving focus within it; commits on blur', () => {
    const state = new TaskRevealState()
    state.observe(ids, texts, 'parent', 0, new Set())
    state.show(ids, texts, 1, 2)
    const edited = texts.map((t,i) => i === 1 ? t + ' edited' : t)
    expect([...state.observe(ids, edited, 'parent', 0, new Set())]).toEqual([1])
    expect([...state.observe(ids, edited, 'child', 0, new Set())]).toEqual([1])
    expect([...state.observe(ids, edited, 'peer', 0, new Set())]).toEqual([])
  })
  it('retains unedited reveals across focus changes but closes them on save or explicit Hide', () => {
    const state = new TaskRevealState()
    state.observe(ids, texts, 'parent', 0, new Set())
    state.show(ids, texts, 1, 2)
    expect([...state.observe(ids, texts, 'peer', 0, new Set())]).toEqual([1])
    expect([...state.observe(ids, texts, 'peer', 1, new Set())]).toEqual([])
    state.show(ids, texts, 1, 2)
    state.hide()
    expect([...state.observe(ids, texts, 'peer', 1, new Set())]).toEqual([])
  })
  it('keeps paste holds despite focus changes, and reveal follows identity on a same-level move', () => {
    const state = new TaskRevealState()
    expect([...state.observe(ids, texts, 'peer', 0, new Set(['parent', 'child']))]).toEqual([1, 2])
    state.show(ids, texts, 1, 2)
    const order = [0,3,1,2]
    expect([...state.observe(order.map(i=>ids[i]!), order.map(i=>texts[i]!), 'peer', 0, new Set())]).toEqual([2])
  })
})

it('Hide affects only the clicked revealed group', () => {
  const reveal = new TaskRevealState()
  const ids = ['root', 'a', 'a-child', 'b']
  const texts = ['Note', 'A', '\tChild', 'B']
  reveal.show(ids, texts, 1, 3)
  expect([...reveal.hideGroup(ids, texts, 2, new Set([1, 3]))]).toEqual(['a', 'a-child'])
  expect([...reveal.shown]).toEqual(['b'])
})
