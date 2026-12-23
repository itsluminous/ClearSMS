package app.clearsms.ui.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardCapitalization

/**
 * Keyboard options for every field whose text ends up in a sent message:
 * the compose bar (conversation, new message and the expanded editor are
 * one field) and the signature appended to messages.
 *
 * GitHub #171: Android keyboards auto-capitalise only when the editor asks
 * with TYPE_TEXT_FLAG_CAP_SENTENCES. Without the flag a sentence stays
 * lowercase even with the keyboard's "Auto-capitalization" switched on.
 * With it, the keyboard's own switch decides: on capitalises the first
 * word of each sentence, off leaves the text as typed. So the app asks
 * for sentences and leaves the choice to the user's keyboard setting.
 *
 * Search, sender, keyword, number and rule-pattern fields keep the default
 * (no capitalisation): their text is matched, not read as prose.
 */
internal val MessageTextKeyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
