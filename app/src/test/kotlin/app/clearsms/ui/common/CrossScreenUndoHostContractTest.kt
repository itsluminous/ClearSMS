package app.clearsms.ui.common

import app.clearsms.domain.model.StartDestination
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * Source-level contract (the repo has no Compose UI harness): every tab a
 * deleted conversation can return to hosts the cross-screen Undo (issue
 * #184), so removing one, or adding a tab without it, fails the build
 * instead of silently losing the Undo.
 */
class CrossScreenUndoHostContractTest {
    private fun source(path: String) = File("src/main/kotlin/app/clearsms/$path").readText()

    private val tabScreens =
        mapOf(
            StartDestination.INBOX to "ui/inbox/InboxScreen.kt",
            StartDestination.FINANCE to "ui/finance/FinanceScreen.kt",
            StartDestination.ALERTS to "ui/alerts/AlertsScreen.kt",
        )

    @Test
    fun `every start tab hosts the cross-screen undo on its own snackbar host`() {
        assertThat(tabScreens.keys).containsExactlyElementsIn(StartDestination.entries)
        for ((tab, path) in tabScreens) {
            val src = source(path)
            assertWithMessage("$tab ($path) must host CrossScreenUndoEffect")
                .that(src)
                .contains("CrossScreenUndoEffect(snackbarHostState)")
            assertWithMessage("$tab ($path) must hand it the Scaffold's own host")
                .that(src)
                .contains("snackbarHost = { SwipeDismissSnackbarHost(snackbarHostState) }")
        }
    }

    @Test
    fun `the deleted conversation returns only to a tab, through returnHomeAfterDelete`() {
        val app = source("ui/navigation/ClearSmsApp.kt")
        assertThat(app).contains("onConversationDeleted = { navController.returnHomeAfterDelete(sections, startDestination) }")
        val vm = source("ui/conversation/ConversationViewModel.kt")
        assertThat(vm).contains("undoNotices.post(UndoUiEvent.Deleted(staged.count), staged.token)")
    }

    @Test
    fun `the snackbar is bounded by the undo window and its undo is token-checked`() {
        val effect = source("ui/common/CrossScreenUndo.kt")
        assertThat(effect).contains("withTimeoutOrNull(windowMs)")
        assertThat(effect).contains("calculateRecommendedTimeoutMillis(")
        assertThat(effect).contains("undoManager.undo(notice.token)")
        assertThat(effect).contains("snackbarHostState.currentSnackbarData?.dismiss()")
    }
}
