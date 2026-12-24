package app.clearsms

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * Source-level invariants for the app lock (GitHub #192), in the spirit of
 * [BalancePrivacyConventionTest]: the wiring that the session logic
 * (AppLockSessionTest) relies on but cannot see.
 */
class AppLockConventionTest {
    private fun source(path: String): String {
        val file = File("src/main/kotlin/app/clearsms/$path")
        assertWithMessage("expected source file $path").that(file.isFile).isTrue()
        return file.readText()
    }

    @Test
    fun `MainActivity reports the app coming and going, sparing rotations`() {
        val text = source("MainActivity.kt")
        assertWithMessage("onStart must tell the lock the app is visible")
            .that(text.substringAfter("override fun onStart()").substringBefore("override fun"))
            .contains("appLock.onAppVisible()")
        assertWithMessage("onStop must report leaving, and say whether it is a configuration change")
            .that(text.substringAfter("override fun onStop()").substringBefore("override fun"))
            .contains("appLock.onAppHidden(changingConfigurations = isChangingConfigurations)")
    }

    @Test
    fun `intents that arrive while locked are held until the unlock`() {
        val onNewIntent =
            source("MainActivity.kt")
                .substringAfter("override fun onNewIntent")
                .substringBefore("override fun")
        assertWithMessage("onNewIntent must ask the lock, not the last drawn status")
            .that(onNewIntent)
            .contains("appLock.isLockedNow()")
        assertWithMessage("a locked intent must be held")
            .that(onNewIntent)
            .contains("heldIntents.addLast(sanitized)")
    }

    @Test
    fun `the recents preview uses the screenshot switch on 13+ and FLAG_SECURE before`() {
        val text = source("MainActivity.kt")
        assertWithMessage("Android 13+ must keep screenshots working")
            .that(text)
            .contains("setRecentsScreenshotEnabled(!hide)")
        assertWithMessage("older versions fall back to FLAG_SECURE")
            .that(text)
            .contains("FLAG_SECURE")
    }

    @Test
    fun `every file picker the app opens is announced as a hand-off first`() {
        // Review round 3, R3-F6: a missing call brings the lock back on the
        // return from that picker.
        val sites =
            mapOf(
                "ui/conversation/AttachmentSave.kt" to listOf("launcher.launch(AttachmentSave.requestFor"),
                "ui/rules/RulesScreen.kt" to listOf("exportLauncher.launch", "importLauncher.launch"),
                "ui/settings/SettingsScreen.kt" to
                    listOf(
                        "backupLauncher.launch",
                        "restoreLauncher.launch",
                        "settingsBackupLauncher.launch",
                        "settingsRestoreLauncher.launch",
                        "backupDirectoryLauncher.launch",
                    ),
            )
        sites.forEach { (file, launches) ->
            val text = source(file)
            launches.forEach { launch ->
                var from = 0
                var seen = 0
                while (true) {
                    val at = text.indexOf(launch, from)
                    if (at < 0) break
                    seen++
                    assertWithMessage("$file: $launch at $at must follow lockHandoff.beforePicker()")
                        .that(text.substring(maxOf(0, at - 120), at))
                        .contains("lockHandoff.beforePicker()")
                    from = at + launch.length
                }
                assertWithMessage("$file must still launch $launch").that(seen).isGreaterThan(0)
            }
        }
    }

    @Test
    fun `every picker the composer opens is announced as a hand-off first`() {
        val attachments = source("ui/components/ComposerAttachments.kt")
        listOf("photoPicker.launch", "camera.launch", "documents.launch").forEach { launch ->
            val before = attachments.substringBefore(launch).takeLast(200)
            assertWithMessage("$launch must follow lockHandoff.beforePicker()")
                .that(before)
                .contains("lockHandoff.beforePicker()")
        }
        val contact = source("ui/components/ContactInsert.kt")
        assertWithMessage("the contact picker must be announced as a hand-off")
            .that(contact.substringBefore("picker.launch(Unit)").takeLast(200))
            .contains("lockHandoff.beforePicker()")
    }

    @Test
    fun `both unlock sheets report themselves so their PIN screen never relocks`() {
        listOf("ui/finance/BalanceReveal.kt", "ui/applock/AppLockGate.kt").forEach { path ->
            val text = source(path)
            assertWithMessage("$path must report the sheet opening").that(text).contains("promptStarted()")
            assertWithMessage("$path must report the sheet closing").that(text).contains("promptFinished()")
        }
    }

    @Test
    fun `unlocking the app never reveals balances`() {
        listOf("applock/AppLock.kt", "ui/applock/AppLockGate.kt", "MainActivity.kt").forEach { path ->
            assertWithMessage("$path must not reveal balances")
                .that(source(path))
                .doesNotContain("balanceVisibility.reveal")
        }
    }
}
