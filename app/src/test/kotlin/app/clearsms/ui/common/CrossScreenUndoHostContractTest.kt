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
    fun `the effect hands the work to the tested ViewModel and uses Material's own timing`() {
        // The orchestration itself is executed by CrossScreenUndoViewModelTest;
        // this only pins that the composable delegates to it, with a Short
        // snackbar timed the way Material times it.
        val effect = source("ui/common/CrossScreenUndo.kt")
        assertThat(
            effect,
        ).contains("viewModel.runUndoSnackbar(notice, snackbarHostState, message, undoLabel, shortSnackbarMs(accessibility))")
        assertThat(effect).contains("override val duration = SnackbarDuration.Short")
        assertThat(effect).contains("calculateRecommendedTimeoutMillis(")
        assertThat(effect).doesNotContain("currentSnackbarData?.dismiss()")
    }
}
