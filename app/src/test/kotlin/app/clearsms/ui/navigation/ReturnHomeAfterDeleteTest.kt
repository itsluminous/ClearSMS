package app.clearsms.ui.navigation

import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.navArgument
import androidx.test.core.app.ApplicationProvider
import app.clearsms.domain.model.EnabledSections
import app.clearsms.domain.model.StartDestination
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.LooperMode

/**
 * Where a conversation deleted from its own overflow menu leaves the user
 * (issue #184): on the tab that shows the Undo - the inbox, or the start
 * tab when the Inbox tab is hidden - and never on a conversation that a
 * restored tab stack held above it.
 */
@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
class ReturnHomeAfterDeleteTest {
    private fun controller(start: String): NavHostController =
        NavHostController(ApplicationProvider.getApplicationContext()).apply {
            navigatorProvider.addNavigator(ComposeNavigator())
            graph =
                createGraph(startDestination = start) {
                    composable(Routes.INBOX) {}
                    composable(Routes.FINANCE) {}
                    composable(Routes.ALERTS) {}
                    composable(Routes.SEARCH) {}
                    composable(
                        Routes.CONVERSATION,
                        arguments =
                            listOf(
                                navArgument("threadId") { type = NavType.LongType },
                                navArgument("messageId") {
                                    type = NavType.LongType
                                    defaultValue = -1L
                                },
                            ),
                    ) {}
                }
        }

    /** A bottom-bar tap, with the options ClearSmsApp's NavigationBarItem uses. */
    private fun NavHostController.selectTab(route: String) =
        navigate(route) {
            popUpTo(graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }

    private fun NavHostController.routes(): List<String?> =
        currentBackStack.value.mapNotNull { it.destination.route }.filter { it.isNotEmpty() && it != graph.route }

    @Test
    fun `from the inbox it pops back to the inbox`() {
        val nav = controller(Routes.INBOX)
        nav.navigate(Routes.conversation(7L))
        nav.returnHomeAfterDelete(EnabledSections(), StartDestination.INBOX)
        assertThat(nav.currentDestination?.route).isEqualTo(Routes.INBOX)
        assertThat(nav.routes()).containsExactly(Routes.INBOX)
    }

    @Test
    fun `from search it returns to the inbox beneath`() {
        val nav = controller(Routes.INBOX)
        nav.navigate(Routes.SEARCH)
        nav.navigate(Routes.conversation(7L))
        nav.returnHomeAfterDelete(EnabledSections(), StartDestination.INBOX)
        assertThat(nav.routes()).containsExactly(Routes.INBOX)
    }

    @Test
    fun `with the Inbox tab hidden it returns to the start tab`() {
        val nav = controller(Routes.FINANCE)
        nav.navigate(Routes.SEARCH)
        nav.navigate(Routes.conversation(7L))
        nav.returnHomeAfterDelete(EnabledSections(inbox = false), StartDestination.FINANCE)
        assertThat(nav.routes()).containsExactly(Routes.FINANCE)
    }

    @Test
    fun `with Finance as the start tab it switches to the inbox and never lands on a saved conversation`() {
        val nav = controller(Routes.FINANCE)
        // Inbox tab, open thread A, back to Finance: [inbox, A] is saved.
        nav.selectTab(Routes.INBOX)
        nav.navigate(Routes.conversation(1L))
        nav.selectTab(Routes.FINANCE)
        // From Finance, open thread B and delete it.
        nav.navigate(Routes.conversation(2L))
        nav.returnHomeAfterDelete(EnabledSections(), StartDestination.FINANCE)

        assertThat(nav.currentDestination?.route).isEqualTo(Routes.INBOX)
        assertThat(nav.routes()).containsExactly(Routes.FINANCE, Routes.INBOX).inOrder()
        // The deleted thread was not saved into Finance's stack either.
        nav.selectTab(Routes.FINANCE)
        assertThat(nav.routes()).containsExactly(Routes.FINANCE)
    }
}
