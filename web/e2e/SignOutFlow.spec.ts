import { test, expect } from '@playwright/test'
import { clearFirestore, gotoApp, seedMultiLineNote } from './support'

/**
 * Mirrors `SignOutFlowTest.kt`.
 *
 * Click "Sign out" in the NavBar → ProtectedRoute drops to <LoginScreen />
 * → assert the "Sign in with Google" button is visible.
 *
 * Note: in emulator mode the app signs in anonymously at module init, but
 * once signed out within this page session it stays out (config.ts only
 * runs the anon sign-in once, gated on `!auth.currentUser`). Each
 * Playwright test gets a fresh page, so the next test re-runs anon
 * sign-in cleanly.
 */
test.describe('SignOutFlow', () => {
  test.beforeEach(async () => { await clearFirestore() })

  test('Sign out returns to LoginScreen', async ({ page }) => {
    await gotoApp(page)
    await seedMultiLineNote(page, 'Signed-in note')
    await setDisplaySetting(page)

    await page.getByRole('button', { name: 'Sign out' }).click()

    // LoginScreen renders APP_NAME, LOGIN_SUBTITLE, and the Google button.
    await expect(page.getByRole('heading', { name: 'TaskBrain' })).toBeVisible()
    await expect(page.getByText('Task management')).toBeVisible()
    await expect(page.getByRole('button', { name: 'Sign in with Google' })).toBeVisible()

    // Nothing may keep listening under the signed-out credentials: the security rules reject
    // every such listener.
    const live = await page.evaluate(() => (window as unknown as { liveListenerLabels: () => string[] }).liveListenerLabels())
    expect(live).toEqual([])
    // An idle detach keeps notes; sign-out must still drop the account's data.
    expect(await notesInStore(page)).toBe(0)
    expect(await displaySetting(page)).toBe('collapsed')
  })

  // Signed out some other way than the button (e.g. a revoked token): the app must still end
  // every listener. Simulated by calling Firebase's signOut directly.
  test('Sign out outside the app still ends every listener', async ({ page }) => {
    await gotoApp(page)
    await seedMultiLineNote(page, 'Signed-in note')
    await setDisplaySetting(page)
    await page.evaluate(async () => {
      const { auth } = await import('/src/firebase/config.ts')
      await auth.signOut()
    })
    await expect(page.getByRole('button', { name: 'Sign in with Google' })).toBeVisible()
    await expect.poll(() => page.evaluate(() =>
      (window as unknown as { liveListenerLabels: () => string[] }).liveListenerLabels())).toEqual([])
    await expect.poll(() => notesInStore(page)).toBe(0)
    await expect.poll(() => displaySetting(page)).toBe('collapsed')
  })
})

async function notesInStore(page: import('@playwright/test').Page): Promise<number> {
  return page.evaluate(async () => (await import('/src/data/NoteStore.ts')).noteStore.getSnapshot().length)
}

/** A collapse setting the signed-in account changed from its default ('collapsed'). */
async function setDisplaySetting(page: import('@playwright/test').Page): Promise<void> {
  await page.evaluate(async () => {
    const { displaySettingsStore } = await import('/src/data/DisplaySettingsStore.ts')
    await displaySettingsStore.set('signOutContext', 'parent', 'hidden', 'expanded')
  })
  expect(await displaySetting(page)).toBe('expanded')
}

async function displaySetting(page: import('@playwright/test').Page): Promise<string> {
  return page.evaluate(async () => (await import('/src/data/DisplaySettingsStore.ts')).displaySettingsStore.resolve('signOutContext', ['parent'], 'hidden'))
}
