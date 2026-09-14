/** Identity-based local reveal state. Text edits commit on group blur or save, not keystrokes. */
export class TaskRevealState {
  readonly shown = new Set<string>()
  private dirty = new Set<string>()
  private previous = new Map<string, string>()
  private editing: string | null = null
  private saveVersion: number | null = null

  observe(ids: string[], texts: string[], focusedId: string | null, saveVersion: number, held: Set<string>): Set<number> {
    const saved = this.saveVersion !== null && this.saveVersion !== saveVersion
    this.saveVersion = saveVersion
    if (saved) { this.shown.clear(); this.dirty.clear(); this.editing = null }
    if (this.editing !== focusedId) this.editing = null
    const present = new Set(ids)
    for (const id of this.shown) if (!present.has(id)) { this.shown.delete(id); this.dirty.delete(id) }
    let owner: string | null = null
    let ownerDepth = -1
    const owners = new Map<string, string>()
    ids.forEach((id, i) => {
      const depth = texts[i]!.match(/^\t*/u)![0].length
      if (depth <= ownerDepth) owner = null
      if (owner == null && this.shown.has(id)) { owner = id; ownerDepth = depth }
      if (owner) owners.set(id, owner)
      if (!saved && this.previous.has(id) && this.previous.get(id) !== texts[i]) {
        if (owner) this.dirty.add(owner)
        if (id === focusedId) this.editing = id
      }
    })
    for (const id of this.dirty) {
      if (focusedId == null || owners.get(focusedId) !== id) { this.shown.delete(id); this.dirty.delete(id) }
    }
    this.previous = new Map(ids.map((id, i) => [id, texts[i]!]))
    return new Set(ids.flatMap((id, i) => this.shown.has(id) || held.has(id) || this.editing === id ? [i] : []))
  }

  show(ids: string[], texts: string[], start: number, end: number) {
    let depth = Infinity
    for (let i = start; i <= end; i++) {
      const current = texts[i]!.match(/^\t*/u)![0].length
      if (current <= depth) { this.shown.add(ids[i]!); depth = current }
    }
  }
  hideGroup(ids: string[], texts: string[], index: number, overrides: Set<number>): Set<string> {
    let start = index
    let owner: number | null = null
    for (let i = 0; i <= index; i++) {
      const depth = texts[i]!.match(/^\t*/u)![0].length
      if (owner != null && depth <= texts[owner]!.match(/^\t*/u)![0].length) owner = null
      if (owner == null && overrides.has(i)) owner = i
    }
    start = owner ?? start
    const depth = texts[start]!.match(/^\t*/u)![0].length
    let end = start + 1
    while (end < ids.length && texts[end]!.match(/^\t*/u)![0].length > depth) end++
    const group = new Set(ids.slice(start, end))
    for (const id of group) { this.shown.delete(id); this.dirty.delete(id) }
    if (this.editing != null && group.has(this.editing)) this.editing = null
    return group
  }
  hide() { this.shown.clear(); this.dirty.clear(); this.editing = null }
}
