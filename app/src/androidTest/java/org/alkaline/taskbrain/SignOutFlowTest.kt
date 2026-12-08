package org.alkaline.taskbrain

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickContentDescription
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickText
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import kotlinx.coroutines.tasks.await
import org.junit.runner.RunWith

/**
 * Taps the top-bar overflow → Sign out and verifies the Google sign-in
 * screen replaces the signed-in nav graph.
 *
 * Leaves auth signed-out at process end. Other test classes recover via
 * [EmulatorTestSupport.requireEmulatorAndSignIn], which mints a fresh
 * anonymous UID; tests that depend on prior emulator state will not see
 * data from runs preceding this one.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SignOutFlowTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Test
    fun signOutReturnsToLoginScreen() {
        val activity = composeTestRule.activity
        val settingsLabel = activity.getString(R.string.action_settings)
        val signOutLabel = activity.getString(R.string.action_sign_out)
        val signInTitle = activity.getString(R.string.google_title_text)
        val signInButton = activity.getString(R.string.sign_in_google)

        composeTestRule.waitAndClickContentDescription(settingsLabel)
        composeTestRule.waitAndClickText(signOutLabel, timeoutMillis = 5_000)

        composeTestRule.waitUntilAtLeastOneExists(hasText(signInButton), 10_000)
        composeTestRule.onNodeWithText(signInTitle).assertIsDisplayed()
        composeTestRule.onNodeWithText(signInButton).assertIsDisplayed()
        // Nothing may keep listening under the signed-out credentials: every such listener is
        // rejected by the security rules (and some surface a sync-failed warning).
        org.junit.Assert.assertEquals(emptyList<String>(), org.alkaline.taskbrain.data.LiveListeners.labels())
    }

    // Signing back in within the same app session must bring the account's notes back: the
    // ViewModel outlives sign-out, so anything started only in its init never restarts.
    @Test
    fun signingBackInReloadsTheAccountsNotes() {
        val activity = composeTestRule.activity
        // Start signed in regardless of test order (the other test leaves the process signed out).
        kotlinx.coroutines.runBlocking {
            val auth = com.google.firebase.auth.FirebaseAuth.getInstance()
            if (auth.currentUser == null) auth.signInAnonymously().await()
        }
        composeTestRule.waitAndClickContentDescription(activity.getString(R.string.action_settings))
        composeTestRule.waitAndClickText(activity.getString(R.string.action_sign_out), timeoutMillis = 5_000)
        composeTestRule.waitUntilAtLeastOneExists(hasText(activity.getString(R.string.sign_in_google)), 10_000)

        kotlinx.coroutines.runBlocking {
            com.google.firebase.auth.FirebaseAuth.getInstance().signInAnonymously().await()
        }
        composeTestRule.waitUntil(15_000) { org.alkaline.taskbrain.data.NoteStore.isLoaded() }
    }
}
