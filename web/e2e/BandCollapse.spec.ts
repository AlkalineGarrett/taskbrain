import { test, expect, type Page } from '@playwright/test'
import { clearFirestore, gotoApp, seedMultiLineNote, unique, waitForNoteInStore, waitForSaved } from './support'

/**
 * Band collapse wiring (docs/band-collapse-settings.md): the note menu sets the open note's
 * context default for FUTURE / HIDDEN / COMPLETED, a chevron overrides one parent, settings
 * persist across reload, embeds follow the open note's context, and none of it touches
 * note content or undo. Mirrors Android `CollapseCompletedMenuTest` / `EmbeddedCollapseCompletedTest`.
 *
 * Fixture is seeded already in band order (seeding does not run the save-time sort).
 * Line indices: 1 Future task, 2 Active task, 3 Parent, 4 Child future, 5 Child active,
 * 6 Child hidden, 7 Child done, 8 Hidden task, 9 Done task.
 */
const FUTURE = '{.start: parse_datetime("2099-01-01 09:00")}'
const fixture = (title: string) => [
  title,
  `☐ Future task ${FUTURE}`,
  '☐ Active task',
  '☐ Parent',
  `\t☐ Child future ${FUTURE}`,
  '\t☐ Child active',
  '\t☐ Child hidden {.prominence: "hidden"}',
  '\t☑ Child done',
  '☐ Hidden task {.prominence: "hidden"}',
  '☑ Done task',
].join('\n')

// Directive lines render as prose + chips (no textarea) until focused, so match rendered text.
const shown = (page: Page, text: string) => expect(page.getByText(text, { exact: true }).first()).toBeVisible()
const notShown = (page: Page, text: string) => expect(page.getByText(text, { exact: true })).toHaveCount(0)
const summaries = (page: Page, label: string) => page.getByText(label, { exact: true })

async function toggleFromMenu(page: Page, band: 'future' | 'hidden' | 'completed') {
  await page.getByTitle('Note menu').first().click()
  await page.getByRole('button', { name: new RegExp(`Collapse ${band}$`) }).click()
}

async function openNote(page: Page, title: string) {
  await page.getByRole('button', { name: 'All notes' }).click()
  await page.getByRole('button', { name: title }).click()
}

test.describe('BandCollapse', () => {
  test.beforeEach(async () => { await clearFirestore() })

  test('note menu sets each band note-wide and persists across reload', async ({ page }) => {
    await gotoApp(page)
    const title = unique('bands')
    const id = await seedMultiLineNote(page, fixture(title))
    await waitForNoteInStore(page, id)
    await openNote(page, title)

    const noteText = () => page.evaluate(async (noteId) => {
      const { noteStore } = await import('/src/data/NoteStore.ts')
      return noteStore.getNote(noteId)?.text
    }, id)
    const before = await noteText()

    // Built-in defaults: FUTURE and COMPLETED expanded, HIDDEN collapsed at both levels.
    await shown(page, 'Future task')
    await shown(page, 'Child future')
    await shown(page, 'Done task')
    await notShown(page, 'Hidden task')
    await notShown(page, 'Child hidden')
    await expect(summaries(page, '(1 hidden)')).toHaveCount(2)

    // The menu offers the three collapsible bands and no ACTIVE item.
    await page.getByTitle('Note menu').first().click()
    for (const band of ['future', 'hidden', 'completed']) {
      await expect(page.getByRole('button', { name: new RegExp(`Collapse ${band}$`) })).toBeVisible()
    }
    await expect(page.getByRole('button', { name: /Collapse active/ })).toHaveCount(0)
    await page.getByTitle('Note menu').first().click()

    await toggleFromMenu(page, 'future')
    await expect(summaries(page, '(1 future)')).toHaveCount(2)
    await notShown(page, 'Future task')
    await notShown(page, 'Child future')

    await page.reload()
    await expect(summaries(page, '(1 future)')).toHaveCount(2)

    await toggleFromMenu(page, 'future')
    await shown(page, 'Future task')
    await shown(page, 'Child future')

    await toggleFromMenu(page, 'completed')
    await expect(summaries(page, '(1 completed)')).toHaveCount(2)
    await notShown(page, 'Done task')
    await toggleFromMenu(page, 'completed')
    await shown(page, 'Done task')

    await toggleFromMenu(page, 'hidden')
    await shown(page, 'Hidden task')
    await shown(page, 'Child hidden')
    await toggleFromMenu(page, 'hidden')
    await expect(summaries(page, '(1 hidden)')).toHaveCount(2)

    // Display settings are not content: the note stays clean and nothing entered undo.
    await waitForSaved(page)
    await expect(page.getByTitle('Undo (Ctrl+Z)')).toBeDisabled()
    expect(await noteText()).toBe(before)
  })

  test('an expanded band stays expanded through editing, save and reopen', async ({ page }) => {
    await gotoApp(page)
    const title = unique('sticky')
    const id = await seedMultiLineNote(page, fixture(title))
    await waitForNoteInStore(page, id)
    await openNote(page, title)
    await toggleFromMenu(page, 'hidden')
    await shown(page, 'Hidden task')

    const active = page.locator('[data-line-index="2"] textarea')
    await active.click()
    await active.press('End')
    await active.pressSequentially(' edited')
    await page.getByRole('button', { name: 'Save', exact: true }).click()
    await waitForSaved(page)
    await shown(page, 'Hidden task')

    await page.getByRole('button', { name: 'All notes' }).click()
    await openNote(page, title)
    await shown(page, 'Active task edited')
    await shown(page, 'Hidden task')
    await shown(page, 'Child hidden')
  })

  test('a parent chevron overrides the note default until the menu resets the band', async ({ page }) => {
    await gotoApp(page)
    const title = unique('chevron')
    const id = await seedMultiLineNote(page, fixture(title))
    await waitForNoteInStore(page, id)
    await openNote(page, title)
    await shown(page, 'Child future')

    await page.locator('[data-line-index="4"]').getByRole('button', { name: 'Collapse future band' }).click()
    await expect(summaries(page, '(1 future)')).toHaveCount(1)
    await notShown(page, 'Child future')
    await shown(page, 'Future task')

    // The menu sets the band note-wide: it clears Parent's own setting along with the default.
    await toggleFromMenu(page, 'future')
    await expect(summaries(page, '(1 future)')).toHaveCount(2)
    await toggleFromMenu(page, 'future')
    await expect(summaries(page, '(1 future)')).toHaveCount(0)
    await shown(page, 'Future task')
    await shown(page, 'Child future')
  })

  test('a collapsed summary row is exactly as tall as a line, so toggling a band shifts nothing', async ({ page }) => {
    await gotoApp(page)
    const childTitle = unique('height-child')
    const childId = await seedMultiLineNote(page, `${childTitle}\n☐ Open\n☐ Hidden {.prominence: "hidden"}\n☑ Closed`)
    await waitForNoteInStore(page, childId)
    const hostTitle = unique('height-host')
    const hostId = await seedMultiLineNote(page, `${hostTitle}\n☐ Host open\n☑ Host closed\n{view(note(id: "${childId}"))}`)
    await waitForNoteInStore(page, hostId)
    await openNote(page, hostTitle)
    await shown(page, 'Closed')

    const heights = () => page.evaluate(() => {
      const h = (el: Element) => Math.round(el.getBoundingClientRect().height * 100) / 100
      const line = h(document.querySelector('[data-line-index="1"]')!)
      // Summary rows are the grid rows that contain a band caret but no editable line.
      const summaries = [...document.querySelectorAll('button[aria-label^="Expand "][aria-label$=" band"]')]
        .map(caret => h(caret.parentElement!))
      return { line, summaries }
    })
    await toggleFromMenu(page, 'completed')
    await expect(summaries(page, '(1 completed)')).toHaveCount(2)
    const measured = await heights()
    expect(measured.summaries.length).toBe(3) // host completed; embedded hidden + completed
    for (const height of measured.summaries) expect(height).toBe(measured.line)
  })

  test('an embedded note follows the open note context, independent of opening it directly', async ({ page }) => {
    await gotoApp(page)
    const childTitle = unique('embedded-child')
    const childId = await seedMultiLineNote(page, `${childTitle}\n☐ Child open\n☑ Child closed`)
    await waitForNoteInStore(page, childId)
    const hostTitle = unique('embedded-host')
    const hostId = await seedMultiLineNote(page, `${hostTitle}\n{view(note(id: "${childId}"))}`)
    await waitForNoteInStore(page, hostId)

    await openNote(page, hostTitle)
    await shown(page, 'Child closed')
    await toggleFromMenu(page, 'completed')
    await notShown(page, 'Child closed')
    await expect(summaries(page, '(1 completed)')).toHaveCount(1)

    // Opened directly, the child uses its own context: still expanded.
    await openNote(page, childTitle)
    await shown(page, 'Child closed')

    // Back in the host, the host's setting still governs the embed.
    await openNote(page, hostTitle)
    await notShown(page, 'Child closed')
  })

  test('the menu still works after a top-level chevron', async ({ page }) => {
    await gotoApp(page)
    const title = unique('chevron-menu')
    const id = await seedMultiLineNote(page, [title, '☐ Active task', '☑ Done task'].join('\n'))
    await waitForNoteInStore(page, id)
    await openNote(page, title)
    await shown(page, 'Done task')

    // The top-level chevron saves a setting on the note itself, which outranks the menu's default.
    await page.getByRole('button', { name: 'Collapse completed band' }).click()
    await notShown(page, 'Done task')
    // The menu reflects what the top level shows (collapsed), so one toggle expands it.
    await toggleFromMenu(page, 'completed')
    await shown(page, 'Done task')
    await toggleFromMenu(page, 'completed')
    await notShown(page, 'Done task')
  })
})
