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
})
