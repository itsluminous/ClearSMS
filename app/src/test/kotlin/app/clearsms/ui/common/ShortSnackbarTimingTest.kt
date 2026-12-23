package app.clearsms.ui.common

import androidx.compose.ui.platform.AccessibilityManager
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The cross-screen Undo holds its action open for exactly as long as
 * Material shows a Short snackbar with an action. That time comes from one
 * call, which must use the arguments Material's own SnackbarDuration timing
 * passes: 4000 ms, icons, text and controls (issue #184).
 */
class ShortSnackbarTimingTest {
    private class RecordingAccessibility(
        private val answerMs: Long,
    ) : AccessibilityManager {
        val calls = mutableListOf<List<Any>>()

        override fun calculateRecommendedTimeoutMillis(
            originalTimeoutMillis: Long,
            containsIcons: Boolean,
            containsText: Boolean,
            containsControls: Boolean,
        ): Long {
            calls += listOf(originalTimeoutMillis, containsIcons, containsText, containsControls)
            return answerMs
        }
    }

    @Test
    fun `asks the accessibility manager the way Material does and returns its answer`() {
        val accessibility = RecordingAccessibility(answerMs = 30_000)
        assertThat(shortSnackbarMs(accessibility)).isEqualTo(30_000)
        assertThat(accessibility.calls).containsExactly(listOf(4_000L, true, true, true))
    }

    @Test
    fun `without an accessibility manager it is Material's plain Short duration`() {
        assertThat(shortSnackbarMs(null)).isEqualTo(CrossScreenUndoViewModel.SHORT_SNACKBAR_MS)
    }
}
