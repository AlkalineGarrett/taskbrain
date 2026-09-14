import { lineHistoryRepo, type LineHistoryEntry } from '@/data/LineHistoryRepository'
import { occurrenceViewEnd } from '@/editor/OccurrenceView'
import { TaskActivationState, TaskBandOrderState } from '@/editor/TaskActivationState'
import { taskMarker, taskBand, VisibilityBand } from '@/dsl/taskAttention'
import { noteStore } from '@/data/NoteStore'
import { DisplayContext, DisplayAncestorsContext } from '@/editor/DisplayContext'
import { bandAncestors, bandAncestorsById, collapsibleBand } from '@/editor/BandCollapse'
import { displaySettingsStore, type CollapsibleBand } from '@/data/DisplaySettingsStore'
import { useEffect, useMemo, useState, useRef, useContext, useSyncExternalStore, useCallback } from 'react'
import { compileTaskAttention } from '@/dsl/taskAttention'
import { applyTaskAttention, type AttentionDisplay } from '@/editor/TaskAttentionDisplay'
import type { EditorController } from '@/editor/EditorController'
import { nearestVisibleLine, toTabIndentedTexts } from '@/editor/CompletedLineUtils'
import { getIndentLevelFromText } from '@/editor/IndentationUtils'
import type { LineState } from '@/editor/LineState'

/** Live render-only deadlines: no content mutation, save, or directive reevaluation on clock ticks. */
export function useTaskAttentionDisplay(base: AttentionDisplay, lines: LineState[], texts: string[], isHopper = false, controller?: EditorController) {
  const key = texts.join('\n')
  const zone = Intl.DateTimeFormat().resolvedOptions().timeZone
  // Text is mutable in place; the derived key invalidates parsing, cursor-only renders do not.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const configs = useMemo(() => texts.map(text => compileTaskAttention(text, zone)), [key, zone])
  const [now, setNow] = useState(Date.now)
  const context = useContext(DisplayContext) ?? controller?.state.parentId ?? ''
  const inherited = useContext(DisplayAncestorsContext)
  const subscribe = useCallback((cb: () => void) => displaySettingsStore.subscribe(context, cb), [context])
  const settingsVersion = useSyncExternalStore(subscribe, displaySettingsStore.snapshot)
  const legacy = noteStore.getBranch(context)?.showCompleted ?? true
  useEffect(() => {
    if (noteStore.getBranch(context)) void displaySettingsStore.seed(context, legacy)
  }, [context, legacy, settingsVersion])
  const ids = lines.map(l => l.effectiveId)
  const idsKey = ids.join(',')
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const byId = useMemo(() => bandAncestorsById(lines), [lines, idsKey])
  const ancestry = new Map<number, string[]>()
  const ancestors = (index: number) => {
    if (!ancestry.has(index)) ancestry.set(index, bandAncestors(lines, index, controller?.state.parentId ?? context, inherited, byId))
    return ancestry.get(index)!
  }
  const collapse = (index: number, band: VisibilityBand) => {
    const type = collapsibleBand(band)
    return type != null && displaySettingsStore.resolve(context, ancestors(index), type, legacy) === 'collapsed'
  }
  const saveVersion = controller?.state.attentionSaveVersion ?? 0
  // Snapshot persisted placement by identity; new draft lines stay active until save.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const savedConfigs = useMemo(() => controller
    ? new Map([...controller.state.savedAttentionTexts].map(([id, text]) => [id, compileTaskAttention(text, zone)]))
    : new Map(lines.map((line, i) => [line.effectiveId, configs[i]!])), [controller, saveVersion, zone])
  const emptyConfig = useMemo(() => compileTaskAttention('', zone), [zone])
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const placementConfigs = useMemo(() => lines.map(line => savedConfigs.get(line.effectiveId) ?? emptyConfig), [savedConfigs, emptyConfig, idsKey])
  const [, refreshDisplay] = useState(0)
  useEffect(() => {
    if (!configs.some(c => c.startMs != null)) return
    let timer: ReturnType<typeof setTimeout>
    const check = () => {
      clearTimeout(timer)
      const time = Date.now()
      setNow(time)
      const future = configs.flatMap(c => c.startMs != null && c.startMs > time ? [c.startMs] : [])
      // Keep observing wall-clock corrections, including moving back across a gate.
      timer = setTimeout(check, Math.min(60_000, ...future.map(at => at - time)))
    }
    check()
    window.addEventListener('focus', check)
    document.addEventListener('visibilitychange', check)
    return () => {
      clearTimeout(timer)
      window.removeEventListener('focus', check)
      document.removeEventListener('visibilitychange', check)
    }
  }, [configs])
  const bandOrder = useMemo(() => new TaskBandOrderState(), [controller])
  useEffect(() => {
    if (!controller) return
    const order = bandOrder.observe(ids, texts, now, zone, controller.state.attentionSaveVersion, placementConfigs)
    if (order) {
      controller.applyBandDisplayOrder(order, now, zone)
      if (order.some((index, i) => index !== i)) refreshDisplay(v => v + 1)
    }
  }, [controller, bandOrder, now, zone, controller?.state.attentionSaveVersion])

  const historyIds = ids.filter((id, i) => configs[i]!.recurring && (!controller || controller.state.isSavedBranchId(id))).sort()
  const historyKey = historyIds.join(',')
  const [history, setHistory] = useState(new Map<string, LineHistoryEntry>())
  const [historyError, setHistoryError] = useState<string | null>(null)
  useEffect(() => {
    let cancelled = false
    if (!historyKey) { setHistory(new Map()); setHistoryError(null); return }
    Promise.all(historyIds.map(id => lineHistoryRepo.readPage(id, 1, null, true)))
      .then(pages => { if (!cancelled) { setHistory(new Map(pages.flat().map(entry => [entry.branchId, entry]))); setHistoryError(null) } })
      .catch(error => { if (!cancelled) setHistoryError(error instanceof Error ? error.message : String(error)) })
    return () => { cancelled = true }
  }, [historyKey, controller?.state.attentionSaveVersion])
  if (controller) {
    controller.state.occurrenceEntries = history
    controller.state.occurrenceError = historyError ?? displaySettingsStore.error
  }

  const activations = useMemo(() => new TaskActivationState(), [controller])
  const activated = activations.observe(ids, configs, now, controller ? noteStore.getBranch(controller.state.parentId)?.updatedAt?.toMillis?.() ?? null : null)
  const activationKey = [...activated].join(',')
  useEffect(() => {
    if (!activationKey) return
    const timer = setTimeout(() => setNow(Date.now()), 5000)
    return () => clearTimeout(timer)
  }, [activationKey])
  if (controller) {
    controller.state.futureLineIds = new Set(ids.filter((_, i) => taskBand(configs[i]!, now) === VisibilityBand.Future))
    controller.state.recentlyActivatedIds = activated
    controller.state.taskMarkers = new Map(ids.map((id, i) => [id, taskMarker(configs[i]!, now)]))
  }
  const display = applyTaskAttention(base, texts, placementConfigs, now, collapse, isHopper)
  const bandHeaders = new Map<number, { band: CollapsibleBand; count: number }>()
  const seenGroups = new Set<string>()
  // Single pass: bucket eligible line counts by (group root, band); each header reads its bucket.
  const groupCounts = new Map<string, number>()
  placementConfigs.forEach((config, i) => {
    if (i === 0) return
    const band = collapsibleBand(taskBand(config, now))
    if (!band) return
    const group = `${ancestors(i)[0]}/${band}`
    groupCounts.set(group, (groupCounts.get(group) ?? 0) + 1)
  })
  placementConfigs.forEach((config, index) => {
    const band = collapsibleBand(taskBand(config, now))
    if (!band || index === 0 || display.effectiveHidden.has(index)) return
    const group = `${ancestors(index)[0]}/${band}`
    if (seenGroups.has(group)) return
    seenGroups.add(group)
    bandHeaders.set(index, { band, count: groupCounts.get(group) ?? 0 })
  })
  const setCollapsed = (index: number, collapsed: boolean, explicitBand?: CollapsibleBand) => {
    const band = explicitBand ?? collapsibleBand(taskBand(placementConfigs[index]!, now))
    if (band) void displaySettingsStore.set(context, ancestors(index)[0] ?? context, band, collapsed ? 'collapsed' : 'expanded').catch(() => refreshDisplay(v => v + 1))
  }
  if (controller) {
    controller.state.displayContextId = context
    controller.state.displayAncestors = inherited
    controller.state.bandHeaders = bandHeaders
    controller.state.setBandCollapsed = setCollapsed
    controller.state.isBandCollapsed = (index, band) => displaySettingsStore.resolve(context, ancestors(index), band, legacy) === 'collapsed'
  }
  if (controller) {
    const slots = new Map<number, string[]>()
    configs.forEach((config, i) => {
      if (!config.recurring || (isHopper && base.effectiveHidden.has(i))) return
      let depth = getIndentLevelFromText(texts[i]!)
      for (let ancestor = i - 1; ancestor >= 0 && depth > 0; ancestor--) {
        const parentDepth = getIndentLevelFromText(texts[ancestor]!)
        if (parentDepth < depth) {
          if (display.effectiveHidden.has(ancestor)) return
          depth = parentDepth
        }
      }
      const end = occurrenceViewEnd(texts, i)
      slots.set(end, [...(slots.get(end) ?? []), ids[i]!])
    })
    controller.state.occurrenceSlots = slots
    display.displayItems = display.displayItems.map(item => item.type === 'placeholder' && !item.scheduled
        ? { ...item, count: item.count + (slots.get(item.endIndex) ?? []).filter(id => history.has(id) && controller.state.tabDepthsFromStructure()[ids.indexOf(id)] === item.indentLevel).length } : item)
    for (const [index, header] of bandHeaders) if (header.band === 'completed') {
      header.count += [...slots.values()].flat().filter(id => history.has(id) && ancestors(ids.indexOf(id))[0] === ancestors(index)[0]).length
    }
  }
  if (controller) controller.state.scheduledHiddenLineIds = new Set([...display.scheduledHidden].map(i => ids[i]!))
  const hiddenIds = new Set(lines.filter((_, i) => display.effectiveHidden.has(i)).map(l => l.effectiveId))
  const hiddenKey = [...hiddenIds].join(',')
  const previousHidden = useRef(new Set<string>())
  useEffect(() => {
    const newlyHidden = [...hiddenIds].some(id => !previousHidden.current.has(id))
    previousHidden.current = hiddenIds
    if (!controller || !newlyHidden) return
    const state = controller.state
    if (hiddenIds.has(state.focusedLineId)) {
      const currentHidden = new Set(state.lines.flatMap((line, i) => hiddenIds.has(line.effectiveId) ? [i] : []))
      const line = state.lines[nearestVisibleLine(toTabIndentedTexts(state.lines), state.focusedLineIndex, currentHidden)]
      if (line) controller.setCursor(line.effectiveId, line.cursorPosition)
    }
    if (state.hasSelection) state.clearSelection()
  }, [hiddenKey, controller])
  return {
    ...display,
    bandHeaders,
    collapseBand: (index: number) => setCollapsed(index, true),
    expandBand: (start: number, _end: number) => setCollapsed(start, false),
  }
}
