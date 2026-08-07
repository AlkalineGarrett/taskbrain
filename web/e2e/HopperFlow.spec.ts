import { test, expect, type Page } from '@playwright/test'
import { clearFirestore, gotoApp, seedMultiLineNote, unique, waitForNoteInStore, waitForSaved } from './support'

/**
 * End-to-end hopper loop (Phase 7). Seeds a context note with three unchecked
 * tasks, and a "Today" note with `[view(hopper(note(id: <ctx>)))]`. Opening
 * Today renders the hopper: only the first unchecked task shows. Checking it and
 * saving re-derives the hopper — the checked task drops and the next rises.
 *
 * This exercises the full RUNTIME chain the unit/instrumentation tests can't:
 * builtin → view → editable filtered session → check → full-note save (no
 * clobber) → directive re-eval → syncHopperFilter → next rises.
 */
function textareaValues(page: Page): Promise<string[]> {
  return page.locator('textarea').evaluateAll((els) =>
    (els as HTMLTextAreaElement[]).map((el) => el.value),
  )
}

test.describe('HopperFlow', () => {
  test.beforeEach(async () => { await clearFirestore() })

  test('hopper shows the next unchecked task; checking it makes the next rise', async ({ page }) => {
    await gotoApp(page)

    const taskA = unique('taskA')
    const taskB = unique('taskB')
    const taskC = unique('taskC')
    const workId = await seedMultiLineNote(page, `Work\n☐ ${taskA}\n☐ ${taskB}\n☐ ${taskC}`)
    await waitForNoteInStore(page, workId)

    const todayTitle = unique('today')
    const todayId = await seedMultiLineNote(page, `${todayTitle}\n[view(hopper(note(id: "${workId}")))]`)
    await waitForNoteInStore(page, todayId)

    // Open Today.
    await page.getByRole('button', { name: 'All notes' }).click()
    await page.getByRole('button', { name: todayTitle }).click()

    // The hopper renders the label + the FIRST unchecked task only. B and C are
    // beyond N=1 → hidden by the filter (no textarea for them).
    await expect.poll(() => textareaValues(page)).toEqual(
      expect.arrayContaining(['Work', taskA]),
    )
    expect(await textareaValues(page)).not.toContain(taskB)
    expect(await textareaValues(page)).not.toContain(taskC)

    // The beyond-N items (B, C) collapse into a neutral "(N more)" placeholder —
    // NOT "(N completed)", since they're unchecked, just deferred.
    await expect(page.getByText('(2 more)')).toBeVisible()
    expect(await page.getByText('completed').count()).toBe(0)

    // Check the top task by clicking its checkbox (the "☐ " prefix — the only
    // unchecked box on the page, inside the hopper).
    await page.getByText('☐', { exact: false }).first().click()

    // Save. Checking an embedded hopper line flips the parent Save button active.
    await page.getByRole('button', { name: 'Save', exact: true }).click()
    await waitForSaved(page)

    // Re-derive: task A is now checked → drops out of the hopper; task B rises.
    await expect.poll(() => textareaValues(page), { timeout: 15_000 }).toEqual(
      expect.arrayContaining(['Work', taskB]),
    )
    expect(await textareaValues(page)).not.toContain(taskA)
    expect(await textareaValues(page)).not.toContain(taskC)
  })

  test('a checked item interspersed among the next-N does NOT fragment the "N more" placeholder', async ({ page }) => {
    await gotoApp(page)

    // ☑ B sits BETWEEN unchecked A and C in document order; E is beyond N=3.
    // The hopper (n=3) shows A, C, D. Hidden = {B (interspersed), E}. The old
    // per-run rendering split this into a mid-list "(1 more)" + a trailing
    // "(1 more)"; it must now be a single trailing "(2 more)".
    const a = unique('A'); const c = unique('C'); const d = unique('D')
    const workId = await seedMultiLineNote(page, `Work\n☐ ${a}\n☑ ${unique('B')}\n☐ ${c}\n☐ ${d}\n☐ ${unique('E')}`)
    await waitForNoteInStore(page, workId)

    const todayTitle = unique('today')
    const todayId = await seedMultiLineNote(page, `${todayTitle}\n[view(hopper(note(id: "${workId}"), n: 3))]`)
    await waitForNoteInStore(page, todayId)

    await page.getByRole('button', { name: 'All notes' }).click()
    await page.getByRole('button', { name: todayTitle }).click()

    await expect.poll(() => textareaValues(page)).toEqual(expect.arrayContaining(['Work', a, c, d]))
    // Exactly ONE placeholder, reading "(2 more)" — no mid-list fragment.
    await expect(page.getByText('(2 more)')).toBeVisible()
    expect(await page.getByText('more', { exact: false }).count()).toBe(1)
  })

  test('hopper on a CHILD sub-note via branch(): shows next task, checking makes the next rise', async ({ page }) => {
    await gotoApp(page)

    // A root "Work" with a sub-note "ProjX" (a child branch) whose OWN children
    // are the tasks. The hopper targets the sub-note by its branchId.
    const projx = unique('ProjX')
    const taskA = unique('taskA')
    const taskB = unique('taskB')
    const taskC = unique('taskC')
    const workId = await seedMultiLineNote(
      page,
      `Work\n${projx}\n\t☐ ${taskA}\n\t☐ ${taskB}\n\t☐ ${taskC}`,
    )
    await waitForNoteInStore(page, workId)

    // Resolve ProjX's real branchId from the reconstructed root note.
    const projxId = await page.evaluate(async ({ rootId, marker }) => {
      const mod = await import('/src/data/NoteStore.ts')
      const note = mod.noteStore.getNote(rootId)
      return note?.lines?.find((l) => l.content.includes(marker))?.branchId ?? null
    }, { rootId: workId, marker: projx })
    expect(projxId).toBeTruthy()

    const todayTitle = unique('today')
    const todayId = await seedMultiLineNote(page, `${todayTitle}\n[view(hopper(branch(id: "${projxId}")))]`)
    await waitForNoteInStore(page, todayId)

    await page.getByRole('button', { name: 'All notes' }).click()
    await page.getByRole('button', { name: todayTitle }).click()

    // Hopper renders the sub-note label + its FIRST unchecked task only.
    await expect.poll(() => textareaValues(page)).toEqual(
      expect.arrayContaining([projx, taskA]),
    )
    expect(await textareaValues(page)).not.toContain(taskB)
    expect(await textareaValues(page)).not.toContain(taskC)

    // Check the top task, save.
    await page.getByText('☐', { exact: false }).first().click()
    await page.getByRole('button', { name: 'Save', exact: true }).click()
    await waitForSaved(page)

    // Re-derive off the CHILD subtree: taskA drops, taskB rises. This is the
    // whole point — save writes the child subtree (descendants keep the original
    // rootId, no tree corruption) and the re-eval of branch() sees the change.
    await expect.poll(() => textareaValues(page), { timeout: 15_000 }).toEqual(
      expect.arrayContaining([projx, taskB]),
    )
    expect(await textareaValues(page)).not.toContain(taskA)
    expect(await textareaValues(page)).not.toContain(taskC)
  })
})
