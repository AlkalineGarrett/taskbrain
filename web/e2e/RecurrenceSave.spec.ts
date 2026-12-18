import { test, expect, type Page } from '@playwright/test'
import { clearFirestore, gotoApp, seedMultiLineNote, unique, waitForNoteInStore, waitForSaved } from './support'

test.beforeEach(async () => { await clearFirestore() })

/**
 * Save-time recurrence (docs/task-prominence.md): checking a recurring task changes only the glyph
 * until save; save advances the line in place and projects the finished occurrence as one ghost
 * row in its sibling COMPLETED band. Unchecking that ghost and saving deletes the history record,
 * restores the occurrence, and records `.reactivated_at`. Mirrors Android `RecurrenceSaveFlowTest`
 * at the data layer.
 */
for (const embedded of [false, true]) {
  test('complete, save, and reverse a recurring occurrence ' + (embedded ? 'inside a view' : 'in the main note'), async ({ page }) => {
    await gotoApp(page)
    const title = unique('recurrence')
    const taskId = await seedMultiLineNote(page, title + '\n☐ Ping {recur(after: "1d")}')
    await waitForNoteInStore(page, taskId)
    let openTitle = title
    if (embedded) {
      openTitle = unique('recurrence-host')
      const hostId = await seedMultiLineNote(page, openTitle + '\n{view(note(id: "' + taskId + '"))}')
      await waitForNoteInStore(page, hostId)
    }
    await page.getByRole('button', { name: 'All notes' }).click()
    await page.getByRole('button', { name: openTitle }).click()

    const row = embedded
      ? page.locator('[data-view-note-id="' + taskId + '"][data-view-line-index="1"]')
      : page.locator('[data-line-index="1"]')
    const ghost = page.locator('[data-occurrence-branch-id] [role=checkbox]')
    const noteText = () => page.evaluate(async (id) => {
      const { noteStore } = await import('/src/data/NoteStore.ts')
      return noteStore.getNote(id)?.text ?? ''
    }, taskId)
    const save = async (p: Page) => {
      await p.getByRole('button', { name: 'Save', exact: true }).click()
      await waitForSaved(p)
    }

    // Checking changes only the glyph: no stamp, no advance, no ghost before save.
    await row.getByText('☐').first().click()
    await expect(row.getByText('☑').first()).toBeVisible()
    await expect(ghost).toHaveCount(0)
    expect(await noteText()).not.toContain('resolved_at')

    await save(page)
    await expect(row.getByText('☐').first()).toBeVisible()
    await expect(ghost).toHaveCount(1)
    await expect(ghost).toHaveText('☑↺')
    // The completed occurrence renders like a live line: its directives evaluated, not source.
    const ghostRow = page.locator('[data-occurrence-branch-id]')
    await expect(ghostRow).not.toContainText('parse_datetime(')
    await expect(ghostRow).toContainText(/recur\(after 1d\)/)
    await expect(ghostRow).toContainText(/\d{4}-\d{2}-\d{2}/)
    await expect.poll(noteText).toMatch(/☐ Ping \{recur\(after: "1d"\)\} \{\.due: parse_datetime\("[^"]+"\)\}$/m)

    // Reversal is staged by unchecking the ghost and applied at save.
    await ghost.click()
    await expect(ghost).toHaveAttribute('aria-checked', 'false')
    await save(page)
    await expect(ghost).toHaveCount(0)
    await expect.poll(noteText).toContain('.reactivated_at')

    await page.reload()
    await expect(ghost).toHaveCount(0)
    await expect(row.getByText('☐').first()).toBeVisible()
  })
}

/** A ghost row isn't a document line: clicking its gutter box selects nothing. Mirrors Android `OccurrenceRowFlowTest`. */
test('clicking a ghost row gutter box selects no line', async ({ page }) => {
  await gotoApp(page)
  const title = unique('ghost-gutter')
  const taskId = await seedMultiLineNote(page, title + '\n☐ Ping {recur(after: "1d")}\nAfter')
  await waitForNoteInStore(page, taskId)
  await page.getByRole('button', { name: 'All notes' }).click()
  await page.getByRole('button', { name: title }).click()
  await page.locator('[data-line-index="1"]').getByText('☐').first().click()
  await page.getByRole('button', { name: 'Save', exact: true }).click()
  await waitForSaved(page)
  await expect(page.locator('[data-occurrence-branch-id]')).toHaveCount(1)

  const selected = page.locator('[class*="selectionGutter"][class*="selected"]')
  await page.locator('[data-occurrence-branch-id] [class*="ghostGutter"]').click()
  await expect(selected).toHaveCount(0)

  // Control: a real line's gutter box does select it.
  await page.locator('[data-line-index="2"] [class*="selectionGutter"]').first().click()
  await expect(selected).toHaveCount(1)
})

/** The "+" at the end of the note goes below the last line's ghost rows, not between the line and them. Mirrors Android `OccurrenceRowFlowTest`. */
test('the bottom plus sits below the last line ghost rows', async ({ page }) => {
  await gotoApp(page)
  const title = unique('ghost-plus')
  const taskId = await seedMultiLineNote(page, title + '\n☐ Ping {recur(after: "1d")}')
  await waitForNoteInStore(page, taskId)
  await page.getByRole('button', { name: 'All notes' }).click()
  await page.getByRole('button', { name: title }).click()
  await page.locator('[data-line-index="1"]').getByText('☐').first().click()
  await page.getByRole('button', { name: 'Save', exact: true }).click()
  await waitForSaved(page)
  const ghost = page.locator('[data-occurrence-branch-id]')
  await expect(ghost).toHaveCount(1)
  const ghostBox = (await ghost.boundingBox())!
  const plusBox = (await page.getByRole('button', { name: 'Add line' }).last().boundingBox())!
  expect(plusBox.y + plusBox.height / 2).toBeGreaterThan(ghostBox.y + ghostBox.height)
})
