package org.alkaline.taskbrain

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.alkaline.taskbrain.EmulatorTestSupport.seedMultiLineNote
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickContentDescription
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickText
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class CopyReferenceFlowTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Test
    fun copyReferenceMenuItemWritesNoteIdToClipboard() {
        val tag = "copyref-${System.currentTimeMillis()}"
        val seedId = seedMultiLineNote("$tag\nbody")

        val allNotesLabel = composeTestRule.activity.getString(R.string.title_note_list)
        composeTestRule.waitAndClickText(allNotesLabel)
        composeTestRule.waitAndClickText(tag)

        val moreOptions = composeTestRule.activity.getString(R.string.action_more_options)
        val copyReferenceLabel = composeTestRule.activity.getString(R.string.action_copy_reference)
        composeTestRule.waitAndClickContentDescription(moreOptions)
        composeTestRule.waitAndClickText(copyReferenceLabel)

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var clipText: String? = null
        instrumentation.runOnMainSync {
            val clip = instrumentation.targetContext
                .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipText = clip.primaryClip?.getItemAt(0)?.text?.toString()
        }
        assertEquals("""note(id: "$seedId")""", clipText)
    }
}
