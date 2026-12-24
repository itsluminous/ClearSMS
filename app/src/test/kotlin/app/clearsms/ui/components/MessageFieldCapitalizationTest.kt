package app.clearsms.ui.components

import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.text.input.KeyboardCapitalization
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File

/**
 * GitHub #171: sentences typed in the message field were never capitalised.
 *
 * Android keyboards (Gboard, the AOSP keyboard) only auto-capitalise when
 * the focused editor asks for it with TYPE_TEXT_FLAG_CAP_SENTENCES; the
 * keyboard's own "Auto-capitalization" switch then decides whether the
 * request is honoured. A field that sets no flag gets lowercase whatever
 * the user chose. This test focuses the real composer field and reads the
 * EditorInfo the keyboard would receive, so it covers the conversation
 * bar, the new-message composer and the expanded editor (all one field).
 */
@RunWith(RobolectricTestRunner::class)
class MessageFieldCapitalizationTest {
    @Test
    fun `message field asks the keyboard to capitalise sentences`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme {
                MessageComposerBar(
                    draft = "",
                    onDraftChange = {},
                    onSend = {},
                    sim = SimUiState(),
                    onCycleSim = { null },
                    onScheduleSend = {},
                    recipientLabel = "Alice",
                )
            }
        }
        idle()

        val root = findRoot(activity.window.decorView)
        val field =
            root.semanticsOwner
                .getAllSemanticsNodes(mergingEnabled = false)
                .single { SemanticsActions.SetText in it.config }
        field.config[SemanticsActions.RequestFocus].action!!.invoke()
        idle()

        val info = EditorInfo()
        val connection = (root as View).onCreateInputConnection(info)
        assertThat(connection).isNotNull()
        assertThat(info.inputType and InputType.TYPE_MASK_CLASS).isEqualTo(InputType.TYPE_CLASS_TEXT)
        assertThat(info.inputType and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
            .isEqualTo(InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        // Multi-line message body, not a single-line field.
        assertThat(info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE)
            .isEqualTo(InputType.TYPE_TEXT_FLAG_MULTI_LINE)
    }

    @Test
    fun `signature field uses the same message keyboard options`() {
        // SignatureDialog is private; pin its wiring at the source level, the
        // way ComposerBarContractTest pins the shared bar.
        val settings = File("src/main/kotlin/app/clearsms/ui/settings/SettingsScreen.kt").readText()
        val dialog = settings.substringAfter("private fun SignatureDialog(").substringBefore("\n}\n")
        assertThat(dialog).contains("keyboardOptions = MessageTextKeyboardOptions")
        assertThat(MessageTextKeyboardOptions.capitalization).isEqualTo(KeyboardCapitalization.Sentences)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun findRoot(view: View): RootForTest = findRootOrNull(view) ?: error("no Compose root under $view")

    private fun findRootOrNull(view: View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findRootOrNull(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }
}
