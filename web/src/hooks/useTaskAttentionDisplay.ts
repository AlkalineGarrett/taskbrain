import { lineHistoryRepo, type LineHistoryEntry } from '@/data/LineHistoryRepository'
import { occurrenceViewEnd } from '@/editor/OccurrenceView'
import { TaskActivationState, TaskBandOrderState } from '@/editor/TaskActivationState'
import { taskMarker, taskBand, VisibilityBand } from '@/dsl/taskAttention'
import { noteStore } from '@/data/NoteStore'
import { TaskRevealState } from '@/editor/TaskRevealState'
import { useEffect, useMemo, useState, useRef } from 'react'
import { compileTaskAttention } from '@/dsl/taskAttention'
import { applyTaskAttention, type AttentionDisplay } from '@/editor/TaskAttentionDisplay'
import type { EditorController } from '@/editor/EditorController'
import { nearestVisibleLine, toTabIndentedTexts } from '@/editor/CompletedLineUtils'
import type { LineState } from '@/editor/LineState'

/** Live render-only deadlines: no content mutation, save, or directive reevaluation on clock ticks. */
export function useTaskAttentionDisplay(base: AttentionDisplay, lines: LineState[], texts: string[], isHopper = false, controller?: EditorController, showCompleted = true) {
  const key = texts.join('\n')
  const zone = Intl.DateTimeFormat().resolvedOptions().timeZone
  // Text is mutable in place; the derived key invalidates parsing, cursor-only renders do not.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const configs = useMemo(() => texts.map(text => compileTaskAttention(text, zone)), [key, zone])
  const [now, setNow] = useState(Date.now)
  const reveal = useMemo(() => new TaskRevealState(), [controller])
  const [, refreshReveal] = useState(0)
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
  const hiddenDrafts = useRef(new Set<string>())
  const holdSaveVersion = useRef(controller?.state.attentionSaveVersion)
  if (holdSaveVersion.current !== controller?.state.attentionSaveVersion) {
    hiddenDrafts.current.clear()
    holdSaveVersion.current = controller?.state.attentionSaveVersion
  }
  const ids = lines.map(l => l.effectiveId)
  const bandOrder = useMemo(() => new TaskBandOrderState(), [controller])
  useEffect(() => {
    if (!controller) return
    const order = bandOrder.observe(ids, texts, now, zone, controller.state.attentionSaveVersion)
    if (order) {
      controller.applyBandDisplayOrder(order, now, zone)
      if (order.some((index, i) => index !== i)) refreshReveal(v => v + 1)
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
    controller.state.occurrenceError = historyError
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
  const held = new Set(controller?.state.attentionHoldIds)
  if (controller) for (const line of lines) if (!controller.state.isSavedBranchId(line.effectiveId)) held.add(line.effectiveId)
  for (const id of hiddenDrafts.current) held.delete(id)
  const visibleOverrides = reveal.observe(ids, texts, controller?.state.lines[controller.state.focusedLineIndex]?.effectiveId ?? null,
    controller?.state.attentionSaveVersion ?? 0, held)
  const stored = controller ? noteStore.getBranch(controller.state.parentId) : null
  useEffect(() => {
    if (!controller) return
    controller.state.showActive = stored?.showActive ?? true
    controller.state.showFuture = stored?.showFuture ?? true
    controller.state.showHidden = stored?.showHidden ?? true
    refreshReveal(v => v + 1)
  }, [controller, stored?.showFuture, stored?.showActive, stored?.showHidden])
  const display = applyTaskAttention(base, texts, configs, now, visibleOverrides, isHopper,
    controller?.state.showFuture ?? true, controller?.state.showHidden ?? true, controller?.state.showActive ?? true)
  if (controller) {
    const slots = new Map<number, string[]>()
    configs.forEach((config, i) => {
      if (!config.recurring || (isHopper && base.effectiveHidden.has(i))) return
      let depth = texts[i]!.match(/^\t*/u)![0].length
      for (let ancestor = i - 1; ancestor >= 0 && depth > 0; ancestor--) {
        const parentDepth = texts[ancestor]!.match(/^\t*/u)![0].length
        if (parentDepth < depth) {
          if (display.effectiveHidden.has(ancestor)) return
          depth = parentDepth
        }
      }
      const end = occurrenceViewEnd(texts, i)
      slots.set(end, [...(slots.get(end) ?? []), ids[i]!])
    })
    controller.state.occurrenceSlots = slots
    if (!showCompleted) {
      display.displayItems = display.displayItems.map(item => item.type === 'placeholder' && !item.scheduled
        ? { ...item, count: item.count + (slots.get(item.endIndex) ?? []).filter(id => history.has(id) && controller.state.tabDepthsFromStructure()[ids.indexOf(id)] === item.indentLevel).length } : item)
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
    canHideScheduled: visibleOverrides.size > 0 && display.revealedScheduled.size > 0,
    hideScheduled: (index?: number) => {
      const group = index == null ? new Set(ids) : reveal.hideGroup(ids, texts, index, visibleOverrides)
      if (index == null) reveal.hide()
      hiddenDrafts.current = new Set([...hiddenDrafts.current, ...[...group].filter(id => held.has(id))])
      refreshReveal(v => v + 1)
    },
    revealScheduled: (start: number, end: number) => {
      for (let i = start; i <= end; i++) hiddenDrafts.current.delete(ids[i]!)
      reveal.show(ids, texts, start, end)
      refreshReveal(v => v + 1)
    },
  }
}
