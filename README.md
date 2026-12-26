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
- **MMS receive & send** - picture messages download automatically and send from the
  photo picker, camera or any file, compressed on-device to the carrier's size limit.
- **Dual SIM** - remembers the SIM for each recipient, shows which SIM will send, and
  tags every message with its SIM.
- **Scheduled and delayed sending** - long-press Send to schedule a message, or add a
  short delay with Cancel before it goes out. Both survive reboots.
- **Delivery status** - Sending, Sent, Delivered from real carrier reports, and Not sent
  with a retry. A failed picture message says why.
- **Organise conversations** - pin, archive and mute conversations, block senders or
  keywords, and recover deleted messages from a 30-day recycle bin.
- **Search** - full-text search over messages, contacts and sender names, with category
  and time filters. A result opens the conversation at that message.
- **Finance dashboard** - debit/credit transactions from bank SMS become accounts, cards
  and spend charts in each message's own currency, with an optional cash wallet and account groups.
- **Bills & reminders** - bills, card due dates, train and flight journeys, and
  deliveries in one Alerts view.
- **OTP handling** - big, copyable OTP notifications, optional auto-copy, and
  configurable auto-delete (24h / 3d / 7d / never).
- **Scam awareness** - heuristic flagging of likely scam/fraud messages.
- **App lock** - an optional lock on the whole app with your phone's screen lock,
  a hidden preview in recent apps, and optional hidden message text in notifications.
- **Shortcuts and sharing** - launcher shortcuts and Direct Share targets for pinned and
  recent conversations, and conversation notifications on Android 11+.
- **Backup & restore** - scheduled local backups of messages and settings to a folder
  you choose. Lock settings never go into a backup file.
- **Material You** - dynamic color on Android 12+, with a curated teal/indigo palette
  on older devices. Light, dark, and system themes.
- **Community rules** - categorization rules are plain JSON, bundled with the app and
  maintained by the community in this repository.

## Planned features

Group-MMS conversations, MMS delivery reports, video compression for MMS, attachments in drafts and scheduled messages, blocked keywords for MMS, bubbles, a conversation details screen, per-conversation notifications, contact names in the blocked-senders list, alphabet fast-scroll in contacts, and encrypted backups.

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
| Hinglish | `b+hi+Latn` | 866 / 916 | 94% |
| German | `de` | 868 / 916 | 94% |
| Spanish | `es` | 868 / 916 | 94% |
| Hindi | `hi` | 866 / 916 | 94% |
| Polish | `pl` | 868 / 916 | 94% |
| Russian | `ru` | 868 / 916 | 94% |
| Chinese (Simplified) | `zh-rCN` | 866 / 916 | 94% |

Coverage counts strings the translation defines, out of 916 translatable items in English (each plural counted once); it measures presence, not quality. Regenerate with `python3 scripts/translation_status.py`.
<!-- translation-status:end -->

## License

[Apache License 2.0](LICENSE)
