# Clear SMS

[![Android CI](https://github.com/itsluminous/ClearSMS/actions/workflows/android.yml/badge.svg)](https://github.com/itsluminous/ClearSMS/actions/workflows/android.yml)
[![Latest release](https://img.shields.io/github/v/release/itsluminous/ClearSMS?sort=semver)](https://github.com/itsluminous/ClearSMS/releases/latest)
[![F-Droid](https://img.shields.io/f-droid/v/app.clearsms?logo=f-droid&color=1976d2)](https://f-droid.org/packages/app.clearsms/)
[![Downloads](https://img.shields.io/github/downloads/itsluminous/ClearSMS/total?logo=github&label=downloads&color=success)](https://github.com/itsluminous/ClearSMS/releases)
[![Rules](https://img.shields.io/badge/dynamic/json?url=https%3A%2F%2Fraw.githubusercontent.com%2Fitsluminous%2FClearSMS%2Fmain%2Fapp%2Fsrc%2Fmain%2Fassets%2Fdefault_rules.json&query=%24.rules.length&label=rules&color=teal)](rules/)
[![Stars](https://img.shields.io/github/stars/itsluminous/ClearSMS?style=flat&color=gold)](https://github.com/itsluminous/ClearSMS/stargazers)
[![Forks](https://img.shields.io/github/forks/itsluminous/ClearSMS?style=flat&color=blue)](https://github.com/itsluminous/ClearSMS/forks)

**Clear SMS** is an open-source, privacy-first SMS app for Android that automatically
organizes your inbox. It categorizes messages (Important / Promotional / Personal / OTP / Spam),
extracts transactions into a personal finance dashboard, surfaces bill reminders, and
handles OTPs intelligently - all completely offline, on your device.

<a href="https://github.com/itsluminous/ClearSMS/releases/latest">
  <img alt="Get it on GitHub" height="80"
       src="docs/badges/get-it-on-github.png" />
</a>
<a href="https://f-droid.org/packages/app.clearsms/">
  <img alt="Get it on F-Droid" height="80"
       src="https://fdroid.gitlab.io/artwork/badge/get-it-on.png" />
</a>
<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22app.clearsms%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fitsluminous%2FClearSMS%22%2C%22author%22%3A%22itsluminous%22%2C%22name%22%3A%22Clear%20SMS%22%2C%22additionalSettings%22%3A%22%7B%5C%22includePrereleases%5C%22%3Afalse%7D%22%7D">
  <img alt="Get it on Obtainium" height="80"
       src="docs/badges/get-it-on-obtainium.png" />
</a>

## Screenshots

| Smart inbox | Finance | Alerts |
| :---: | :---: | :---: |
| ![Inbox](docs/screenshots/inbox.png) | ![Finance dashboard](docs/screenshots/finance.png) | ![Alerts](docs/screenshots/alerts.png) |

| Account detail | Settings | Search |
| :---: | :---: | :---: |
| ![Account detail](docs/screenshots/account-detail.png) | ![Settings](docs/screenshots/settings.png) | ![Search](docs/screenshots/search.png) |

| Parsed notifications | OTP notification | Balance lock | Dark theme |
| :---: | :---: | :---: | :---: |
| ![Parsed transaction notifications](docs/screenshots/notifications.png) | ![OTP notification](docs/screenshots/otp-notification.png) | ![Biometric balance lock](docs/screenshots/balance-lock.png) | ![Dark theme](docs/screenshots/dark-inbox.png) |

## Features

- **Smart inbox** - messages are automatically sorted into Important, Promotional,
  Personal, Unknown, OTP, and Spam using a transparent, regex-based rules engine (no ML black box).
- **MMS receive & send** - picture messages download automatically and can be
  sent from the compose bar (attach from the photo picker, camera, or any
  file; images are compressed to carrier limits on-device). MMS already on
  the phone is imported too - received and sent - so picture messages that
  arrived, or that you sent from another app, before Clear SMS became your
  default app still show up. Both directions
  ride the Android system's MMS service, over the carrier network only - see
  Privacy Principles. Image bubbles, a full-screen viewer, and attachment
  files stored app-privately. You can also share an image straight from your
  gallery into a new message. Where a carrier has switched MMS off entirely,
  the compose bar's "+" menu drops its attachment rows rather than offering
  a send that can only fail (its insert-a-contact row stays, since that is
  text). Group MMS is attributed to its sender; a
  dedicated group-conversation UI is not built yet, and MMS delivery reports
  are not supported (sent messages cap at "Sent").
- **Finance dashboard** - debit/credit transactions are extracted from bank SMS into
  accounts, credit cards, and spend summaries with hand-rolled Compose charts.
- **Bills & reminders** - upcoming bills and payment due dates in one Alerts view.
- **OTP handling** - big, copyable OTP notifications, optional auto-copy, and
  configurable auto-delete (24h / 3d / 7d / never).
- **Scam awareness** - heuristic flagging of likely scam/fraud messages.
- **App lock** - an optional lock on the whole app with your phone's screen lock,
  a hidden preview in recent apps, and optional hidden message text in notifications.
- **Material You** - dynamic color on Android 12+, with a curated teal/indigo palette
  on older devices. Light, dark, and system themes.
- **Community rules** - categorization rules are plain JSON, bundled with the app and
  maintained by the community in this repository.

## Feature checklist

Everything shipped, and what's on the roadmap:

**Messaging**
- [x] SMS send & receive (default-SMS-app role, catch-up import when the role is regained)
- [x] MMS receive (auto-download, image bubbles, full-screen viewer, retry on failure), including a catch-up import of MMS already on the phone - messages that arrived before Clear SMS became the default app, or while another app held the role, are read out of the shared system store with their text and images. MMS *sent* from another app are imported too, as your own messages, shown as Sent (no delivery report exists for them, so Delivered is never claimed); drafts, queued and failed sends are left alone
- [x] Photo / Camera / Any file hidden from the compose bar's "+" menu on a SIM whose carrier config says MMS is switched off, so an attachment is never offered where it can only fail
- [x] Insert a contact as plain text: "+" → Contact opens the system's own phone-number picker and puts "Name: number" into the message at the cursor (no vCard, no MMS; works whether or not the carrier supports MMS, and the name goes through "strip accents" like any typed text)
- [x] Turn off sending picture messages yourself (Settings → Messages → Send picture messages) - for a carrier that has dropped MMS without saying so in its config; receiving is unaffected
- [x] MMS send (photo picker / camera / any file, SIM-aware; images are compressed on-device to fit the sending SIM's carrier size limit, and anything that still will not fit is refused before the carrier is ever contacted)
- [x] Dual-SIM (per-recipient SIM memory, SIM tags on messages); the compose bar shows the slot that will send, long-press names it, and it takes the system's own SIM colour where that stays legible
- [x] Message scheduling (long-press Send; survives reboots)
- [x] Optional delay before sending, with a Cancel that puts the text back for editing (off by default; survives the app being killed)
- [x] Opens `sms:`, `smsto:`, `mms:` and `mmsto:` links from other apps, with recipient and body prefilled
- [x] Per-thread drafts with inbox preview
- [x] A recipient who already has a conversation opens it: picking them from the suggestions pushes their thread over the composer (Back returns to the composer with everything still in it), and arriving with them prefilled - the contacts app's own message shortcut, an `sms:` link - replaces the composer with their thread. Typed text and attached images travel along, shown in the thread's compose bar without becoming its saved draft until edited. A recipient with no history stays on the compose screen
- [x] The optional send delay applies wherever a message is sent - the new-message screen and a conversation share one send path - and its Cancel bar follows the message into the thread it created
- [x] Expand the compose box to fill the screen for long messages (both the standalone composer and a conversation)
- [x] Delivery status: Sending / Sent / Delivered (real reports only) / Not sent + retry (a failed MMS says why in the phone's own terms - no MMS connection, carrier MMS settings missing, refused by the carrier; a failed SMS says when the phone had no service, or when the phone's own premium-short-code guard blocked the send - and the diagnostic report records the raw platform result code); a single tick on sent and a double tick on delivered bubbles (never on failed, in-flight, scheduled or MMS-delivered), each announced to screen readers
- [x] Share & forward selected messages; share text or images from other apps into a new message
- [x] Selection bar with Copy, Delete, More details and Forward/Share, in an order you can rearrange (Settings → Messages → Message action order)
- [x] Per-message details (type, to/from, sent & received time - the Sent row is omitted when the network reported no sent time - delivery time when a real report exists, a plain "Yes" when a report exists but no time was recorded, and failure reason)
- [x] Replies to numeric short codes (the "reply WEITER to re-enable data" case); a short code you saved as a contact opens the composer directly, and an alphanumeric sender id explains that the phone cannot address a reply to a name instead of pretending the sender refuses them
- [x] Tappable links, phone numbers and UPI payment links in messages (tapping a number opens the dialer; scam-flagged messages warn first)
- [x] Undo for delete & archive (Gmail-style snackbar)
- [x] Pull down at the top of the inbox to reveal a hidden Archived row under the filter pills, with the archived conversation count and the newest senders, or "Nothing archived" when the archive is empty; tapping it opens the Archived screen. It stays open until scrolled out of view, a fling never opens it, and it is off in selection mode. With a screen reader, Switch Access or a keyboard the row is always shown, and the title offers a "Show archived" action
- [x] Turn archiving off entirely (Settings → Messages → Archived messages): the inbox then offers no Archive swipe, no Archive in the selection bar and no Archived row. Turning it off while conversations are archived first asks, then puts every one of them back in the inbox with the other messages (nothing is deleted); Cancel leaves archiving on. The Archived screen stays reachable from that Settings row
- [x] Delete a whole conversation from inside it: three-dot menu → Delete conversation asks the same question the inbox does (recycle bin or delete forever, by the bin setting), then returns to the inbox, where Undo restores it
- [x] Strip accents before sending, so one diacritic does not turn a single SMS into several (opt-in setting; applies silently, and only when it actually saves a message)
- [x] Configurable swipe dead zone with a live translucent preview, for phones where scrolling triggered swipe actions
- [x] Swipe-away in-app notification bars ("Message sent", schedule confirmations); swiping an UNDO bar keeps the deletion
- [x] Recycle bin (on by default, 30-day retention, restore & delete-forever; tap a binned message to read it in full first)
- [x] Call button in a conversation, and tap-the-name to view or create the contact (service senders explain themselves instead of doing nothing)
- [x] Call action on message notifications, offered only for a number a person would dial (short codes and alphanumeric sender ids get no button, on the notification or in the conversation); by default it opens the dialer with the number filled in and you press call yourself
- [x] Direct call (Settings → Messages, off by default; also a switch under Call in the notification-action picker): the Call button in a conversation and on a notification places the call immediately with no confirmation. One setting governs both surfaces. It needs the phone-call permission, which is asked for only when you switch it on - a denied request leaves the toggle off, a later revocation switches it back off, and a tap with the permission missing opens the dialer instead of doing nothing
- [x] Pinned conversations
- [x] Sort conversations and messages by the sender's network send time instead of the time the phone received them (Settings → Messages; the sent time is stored per message and falls back to the received time when the network reported none)
- [x] Blocked senders & blocked keywords (both go straight to the bin, silently; blocking also bins the existing conversation)
- [x] Mute a sender: messages still arrive and appear, but never notify (scam warnings still do); muted threads are marked in the inbox and conversation
- [x] Launcher shortcuts (long-press the app icon, Android 7.1+): "New message" plus your pinned and most recent conversations with their inbox avatars, as many as the launcher's own budget allows; blocked, muted, binned and spam conversations never appear, and a shortcut disappears the moment its thread does. The conversation shortcuts can be turned off in Settings → Messages (the setting says plainly that names and photos are handed to the launcher and the share sheet)
- [x] Direct Share targets (Android 10+): the same pinned and recent conversations appear in the system share sheet's direct-share row when another app shares text or a single picture; a pick opens the composer with that conversation prefilled and the content carried in, never auto-sent. Same shortcuts, same exclusions and the same single setting as the launcher shortcuts - only conversations with a number the phone can address are offered, since the composer cannot send to an alphanumeric sender id
- [ ] Contact names (instead of bare numbers) in the blocked-senders list
- [x] Conversation notifications (Android 11+): a message notification names its conversation shortcut, so it files under the system's Conversations section with per-conversation controls; when the shortcut is absent (setting off, outside the launcher's budget, excluded thread) the notification is posted exactly as before - a missing shortcut never delays or drops a message
- [ ] Bubbles - would need a dedicated resizeable, embeddable conversation activity and a floating conversation UI on top of the shortcut plumbing
- [ ] Group-MMS conversation UI (group messages currently attribute to their sender)
- [ ] MMS delivery reports
- [ ] Attachments persisted in drafts
- [ ] Scheduling for messages with attachments (currently SMS-only)
- [ ] Blocked keywords applied to MMS bodies
- [ ] Video compression for MMS (oversized videos are refused with a clear
      message; real transcoding needs MediaCodec/Media3 Transformer)

**Smart inbox**
- [x] Automatic categorization: Important / Promotional / Personal / OTP / Unknown / Spam (466 community rules + 715k sender directory)
- [x] Automatic full re-sort after an app update ships new rules, with a progress banner in the inbox
- [x] A rule added from a message applies to that sender's existing messages at once (body-only rules point you at the full re-sort instead)
- [x] One-step "Always sort as" rules from a message, no regex needed; the full editor explains any rejection. The rule picks the category only: a bank's transactions, bills and balance alerts are still read into Finance and Alerts, and a money message is never left in Promotional or Spam
- [x] Category filter pills: choose which are visible and drag them into the order you want, on the Inbox, Finance and Alerts tabs (tags hidden under single-category filters)
- [x] Tap the title bar to jump back to the top of a long list
- [x] Hide whole sections you do not use (Inbox, Finance or Alerts) from Settings - the tab disappears and its notifications stop; at least one stays on
- [x] Full-text search with category & time filters, matching contact and sender names as well as message text
- [x] Tapping a search result opens the conversation at that message and highlights it, however old it is
- [x] Scam-awareness flagging
- [x] Rule manager: search, enable/disable, tap-to-edit your rules, duplicate bundled ones
- [x] Contact suggestions while typing a recipient (compose) or a sender to block
- [ ] Alphabet fast-scroll in the contact list

**Finance & alerts**
- [x] Transactions extracted into accounts, cards & wallets with spend charts
- [x] Balance tracking with biometric balance lock
- [x] Amounts in the message's own currency - detected from the message, then from the SIM's country or the device locale, with a Settings override - and totals are never summed across currencies (each summary speaks one currency; other-currency rows are counted, not added)
- [x] Bills, autopay, insurance & credit-card due reminders (CRED, BOBCARD statements and undated bills included)
- [x] Train & flight journeys in Alerts (including compact Indian Railways PNR messages)
- [x] Deliveries with courier & tracking id
- [x] Time-aware alerts with a complete, restorable "Older" archive
- [x] Cross-bank UPI duplicate collapsing; retirement contributions as credits
- [x] Optional cash wallet (Settings → Finance → Track cash, off by default): a cash balance you enter yourself, shown as the last row in Accounts, with quick add, edit, delete with undo, and Count cash to correct the balance (the correction is never counted as spending). It is kept apart from every SMS figure, in one currency, and travels in message backups
- [x] Account groups: put an account in Personal, Business or Other (and give it a nickname) from its detail screen, then pick a group on the "This month" card to count only those accounts. The selector appears only once an account is in a group, the account, card and transaction lists always show everything, and transactions the app cannot tie to an account count in All accounts only. An account shown as "Unknown bank" cannot be grouped until a message names its bank, and if an app update later renames a bank, set that account's group again
- [ ] Conversation details screen (per-sender rename, category & finance view)
- [ ] Per-conversation custom notifications

**Notifications & OTP**
- [x] Parsed transaction notifications with semantic colors and brand logos
- [x] Big copyable OTP notifications, auto-copy, auto-delete policies, one-shot cleanup
- [x] Always-visible Copy OTP button on OTP messages in a conversation
- [x] Notifications clear when messages are read in-app (recycle-bin-aware actions)
- [x] Missed-message notifications after signal loss or default-app switches
- [x] Messages from unrecognised senders get their own notification category, on by default
- [x] A Settings shortcut into Android's own per-category notification settings
- [x] App lock (Settings → Privacy → Lock app, off by default): the app opens on its own lock screen and asks for the phone's screen lock (fingerprint, face, PIN, pattern or password); Cancel keeps the lock screen up with an Unlock button, it never closes the app. Lock again after 1, 5 or 15 minutes away (default 1), every time you leave, or when the screen turns off. The camera, photo, file and contact pickers the app opens do not count as leaving. Notification taps, shares, links and launcher or Direct Share shortcuts wait behind the lock and finish after the unlock. Its preview is hidden in recent apps (Android 13+ keeps screenshots working; older versions block them). With no screen lock on the phone the lock pauses and the inbox says so
- [x] Hide message text in notifications (opt-in, with the app lock on): every message notification shows only the sender and "New message". Reply and Mark as read stay, Share opens the conversation (behind the lock when the app is locked), Delete is left to the app, OTP codes still show without the rest of the message, and bill reminders show only their title
- [x] Show balance moved to Settings → Privacy beside the app lock; it keeps its own meaning, so unlocking the app never shows balances

**Data & privacy**
- [x] Fully offline: no INTERNET permission (sole exception: the system's carrier MMS transaction)
- [x] One opt-in permission, named honestly: CALL_PHONE is declared (Android allows no conditional declaration, so every install lists "make and manage phone calls") but requested only when you turn Direct call on, and never used while it is off
- [x] Local backup & restore for messages AND settings (timestamped files, chosen folder, scheduled)
- [x] Settings backup with security-sensitive keys excluded by design (the app lock, the balance lock and Direct call never ride a file), and your own rules travel with it. Account groups and nicknames ride the file too, keyed by bank name and the last four digits, so keep backup files private
- [x] Share diagnostic logs from Settings when reporting a bug - the app records no message text, contacts, numbers, OTPs or account numbers, you preview the exact text first, and you choose whether sender IDs are masked
- [x] Settings organised into sections, with search that reaches settings inside them
- [ ] Encrypted backups

## Privacy Principles

- **Offline by design.** The app requests no INTERNET permission and makes no
  network calls of its own - no servers, no telemetry, no analytics. The one
  exception is inherent to MMS: retrieving a picture message is a transaction
  the *Android system's* MMS service performs with your carrier's MMSC over
  the carrier network. That transaction is how the MMS protocol works, never
  leaves the carrier network, and involves no third party.
- **Minimal permissions, and no permission used behind your back.** The
  manifest asks for what a default SMS app needs, plus one opt-in: the
  phone-call permission behind *Settings → Messages → Direct call*. Android
  offers no way to declare a permission conditionally, so it appears in the
  app's permission list for everyone - but it is requested only at the moment
  you switch Direct call on, and while the toggle is off (the default) every
  Call button opens the dialer prefilled, exactly as it would without the
  permission.
- **No proprietary dependencies.** No Firebase, no Play Services - pure AOSP compatible.
- **Your data stays on your device.** Backups are local files you control.
- **Transparent categorization.** Every rule is human-readable JSON you can inspect,
  edit, export, and contribute back.

## Building

Requirements, the CI check commands, and notes on the release APK (R8-shrunk,
not obfuscated, reproducible for F-Droid) are in [docs/building.md](docs/building.md).

## Release signing (CI)

How CI signs release APKs, which repository secrets to configure, and how a
`v*` tag becomes a GitHub Release are in
[docs/release-signing.md](docs/release-signing.md).

## Contributing Rules

Categorization rules are plain JSON under [`rules/`](rules/), bundled into the
APK at build time. [docs/contributing-rules.md](docs/contributing-rules.md)
covers the two ways to contribute (pull request, or *Settings → Rules → Share
rules with developer* from the app), auditing your own inbox for missing rules
with `scripts/audit_rule_coverage.py`, the sender ID database, the brand
identity table, and the bundled sender logos. The JSON schema itself is in
[CONTRIBUTING.md](CONTRIBUTING.md).

## Translations

The app ships in English and welcomes partial community translations -
untranslated strings fall back to English automatically. How to translate
(copy `values/` to `values-<code>/`, plural quantities, positional
arguments, testing, and why it must be a pull request) is in
[docs/translating.md](docs/translating.md). The table below is generated
by `scripts/translation_status.py` and checked by a unit test.

<!-- translation-status:start -->
<!-- Generated by scripts/translation_status.py - do not edit by hand. -->
| Language | Code | Translated | Coverage |
| --- | --- | ---: | ---: |
| Hinglish | `b+hi+Latn` | 864 / 914 | 94% |
| German | `de` | 866 / 914 | 94% |
| Spanish | `es` | 866 / 914 | 94% |
| Hindi | `hi` | 864 / 914 | 94% |
| Polish | `pl` | 866 / 914 | 94% |
| Russian | `ru` | 866 / 914 | 94% |
| Chinese (Simplified) | `zh-rCN` | 864 / 914 | 94% |

Coverage counts strings the translation defines, out of 914 translatable items in English (each plural counted once); it measures presence, not quality. Regenerate with `python3 scripts/translation_status.py`.
<!-- translation-status:end -->

## License

[Apache License 2.0](LICENSE)
