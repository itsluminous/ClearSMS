package app.clearsms.ui.applock

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.biometric.BiometricManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import app.clearsms.R
import app.clearsms.applock.AppLockStatus
import app.clearsms.ui.finance.BalanceUnlock
import app.clearsms.ui.finance.UnlockDecision

/**
 * Everything the lock gate needs from the activity (GitHub #192). The
 * states are Compose states the activity writes on the main thread in
 * onStart, so the first frame after the app comes back already shows the
 * right screen.
 */
class AppLockGateModel(
    val status: State<AppLockStatus>,
    /** A share or compose intent is waiting behind the lock: the lock screen says so. */
    val sharePending: State<Boolean>,
    /** Bumped each time the app comes on the screen locked; see [claimAutoPrompt]. */
    val appearance: State<Int>,
    val handoff: AppLockHandoff,
    /** Whether the unlock sheet should open by itself for this [appearance]. */
    val claimAutoPrompt: (Int) -> Boolean,
    val onUnlocked: () -> Unit,
    /** The phone turned out to have no screen lock: the lock pauses. */
    val onDeviceLockMissing: () -> Unit,
    /** Back on the lock screen: leave the app without closing it. */
    val onLeave: () -> Unit,
)

/**
 * Draws [content] only while the app lock lets it be seen.
 *
 * - The app's screens are composed only while the lock is open
 *   ([composesContent]). While it is locked, or the settings are still
 *   being read, they are not in the composition at all, so a notification
 *   tap, share, shortcut or link waits unread and unnavigated, and nothing
 *   of the app can show or act. Hiding the screens in place would not be
 *   enough: dialogs, menus and sheets draw in windows of their own, above
 *   the lock screen, and hidden controls stay reachable from a keyboard.
 * - Their saveable state is kept across a lock in a [SaveableStateHolder]
 *   (the navigation stack, scroll positions, saved fields), and their
 *   ViewModels stay alive, so the user comes back to where they were. A
 *   dialog that was open is closed by the lock.
 *
 * [model] null means no lock is wired in (previews, tests): [content] is
 * shown as is.
 */
@Composable
fun AppLockGate(
    model: AppLockGateModel?,
    content: @Composable () -> Unit,
) {
    if (model == null) {
        content()
        return
    }
    val status by model.status
    val saved = rememberSaveableStateHolder()
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(status.open) {
        if (!status.open) keyboard?.hide()
    }
    CompositionLocalProvider(
        LocalAppLockHandoff provides model.handoff,
        LocalAppLockPaused provides (status == AppLockStatus.PAUSED),
    ) {
        Box(Modifier.fillMaxSize()) {
            if (composesContent(status)) {
                saved.SaveableStateProvider(CONTENT_STATE_KEY) { content() }
            }
            when (status) {
                AppLockStatus.LOCKED -> {
                    AppLockScreen(model)
                }

                AppLockStatus.LOADING -> {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
                }

                else -> {
                    Unit
                }
            }
        }
    }
}

/** Whether the app's own screens may be in the composition for [status]. */
internal fun composesContent(status: AppLockStatus): Boolean = status.open

private const val CONTENT_STATE_KEY = "app-content"

/**
 * The lock screen: what is locked, how to unlock it, and an Unlock button
 * that is always there. The system unlock sheet opens by itself once per
 * appearance; Cancel on it leaves this screen up so the user can try
 * again. The two cases where there is nothing to prompt are handled the
 * way the balance lock handles them: no screen lock pauses the lock (the
 * inbox explains), and an unavailable check explains and stays locked.
 */
@Composable
private fun AppLockScreen(model: AppLockGateModel) {
    val context = LocalContext.current
    var unavailable by remember { mutableStateOf(false) }
    val promptTitle = stringResource(R.string.app_lock_prompt_title)
    val promptSubtitle = stringResource(R.string.balance_unlock_subtitle)
    val screenTitle = stringResource(R.string.app_lock_title)

    val requestUnlock: () -> Unit = {
        val canAuthenticate = BiometricManager.from(context).canAuthenticate(BalanceUnlock.AUTHENTICATORS)
        when (BalanceUnlock.decide(canAuthenticate)) {
            UnlockDecision.PROMPT -> {
                val activity = context.findFragmentActivity()
                if (activity == null) {
                    unavailable = true
                } else {
                    model.handoff.promptStarted()
                    BalanceUnlock.prompt(activity, promptTitle, promptSubtitle) { ok ->
                        model.handoff.promptFinished()
                        if (ok) model.onUnlocked()
                    }
                }
            }

            // The screen lock was removed while the app was locked: there is
            // nothing to unlock with, so the lock pauses and the inbox says
            // why (removing a screen lock needs the old one).
            UnlockDecision.NO_DEVICE_LOCK -> {
                model.onDeviceLockMissing()
            }

            UnlockDecision.UNAVAILABLE -> {
                unavailable = true
            }
        }
    }

    // Keyboard users land on Unlock, the one control on the screen.
    val unlockFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { unlockFocus.requestFocus() } }

    val appearance by model.appearance
    LaunchedEffect(appearance) {
        if (model.claimAutoPrompt(appearance)) requestUnlock()
    }
    BackHandler(onBack = model.onLeave)

    Surface(
        modifier = Modifier.fillMaxSize().semantics { paneTitle = screenTitle },
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 32.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier.size(88.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(44.dp),
                )
            }
            Spacer(Modifier.height(24.dp))
            Text(
                text = screenTitle,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().semantics { heading() },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.app_lock_body),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            if (model.sharePending.value) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.app_lock_share_pending),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(24.dp))
            Button(onClick = requestUnlock, modifier = Modifier.focusRequester(unlockFocus)) {
                Icon(Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.app_lock_unlock))
            }
        }
    }

    if (unavailable) {
        AlertDialog(
            onDismissRequest = { unavailable = false },
            title = { Text(stringResource(R.string.balance_unavailable_title)) },
            text = { Text(stringResource(R.string.app_lock_unavailable_text)) },
            confirmButton = {
                TextButton(onClick = { unavailable = false }) { Text(stringResource(R.string.action_ok)) }
            },
        )
    }
}

/** Walks the context chain to the hosting [FragmentActivity], if any. */
private tailrec fun Context.findFragmentActivity(): FragmentActivity? =
    when (this) {
        is FragmentActivity -> this
        is ContextWrapper -> baseContext.findFragmentActivity()
        else -> null
    }
