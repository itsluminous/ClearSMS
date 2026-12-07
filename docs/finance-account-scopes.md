# Finance: account scopes and personalized dashboard

## Motivation

People who receive bank SMS messages for multiple personal, family and business accounts on one phone may want to review those accounts separately. Finance previously summarized all detected accounts together. This feature adds local reporting preferences without changing the underlying SMS, transactions or bank recognition.

## Features

- All, Personal, Business, Other and explicit Custom account scopes, with persistent selection and classification.
- Configurable group names and optional group subtitles. Group identity remains independent of the display name.
- Optional individual bank account subtitles, such as Self or Family, displayed below the detected bank name. The detected bank identity, logo and masked account number remain unchanged.
- Rounded, color-coded scope pills, with light and dark theme colors.
- Consistent scoping of the existing monthly figures, account and card sections, transaction lists and counts. The existing exclusion and currency rules are preserved.
- A separate last-reported bank balance summary, grouped by currency, based on stored SMS-reported savings-account balances. Missing or old account updates are flagged. It is not a live bank balance or a reconciled statement; card limits and wallets are excluded.

## Implementation

- Account identity uses the exact bank name and masked account identifier already present in the account model. An authoritative linked account ID takes precedence for transaction attribution. Ambiguous or unassigned rows remain available in All.
- The account filter is isolated from SMS parsing and applied before monthly aggregation and pagination. Existing transfer/card-payment exclusion semantics are retained.
- Settings are saved atomically through the existing preferences repository and included in the existing settings-backup mechanism. Older preferences without display labels remain readable; new accounts are unclassified by default. The optional account subtitle is display-only.
- Finance uses its existing balance visibility gate. The account editor is a separate framework-managed dialog; its text fields are covered by the keyboard-inset convention test.
- No database migration, SMS-rule changes, external service, new permissions or new dependencies are introduced.

## Development history

1. Core implementation: persistent account selection, exact account identity, scope resolution, Finance integration and focused tests.
2. First integrated version: combined reported bank balances, configurable group headings and subtitles, and regression tests. Formatting, translation coverage and dialog keyboard ownership were checked during iterative verification.
3. Refinement after device feedback: individual bank-account subtitles instead of relying on group subtitles, a compact balance display and rounded colored scope pills. Existing group-heading configuration was retained.
4. Release optimisation: the existing upstream R8/resource shrinking configuration was used for the separate test build; no optimisation change is required in this contribution.

This branch preserves the two integrated feature milestones as separate commits. Intermediate private build and signing experiments are deliberately excluded. The upstream package identity, release configuration, workflow files and licence remain unchanged.

## Verification

The integrated feature snapshots passed automated Android compilation, Kotlin formatting checks, Android lint and the complete unit-test task in a separate test application. The final feature snapshot also passed a release-shrunk build, the upstream offline HTTP-client guard, and debug/release lint. A user installed the final feature version and reported the dashboard improvements working; the optimised version was subsequently installed and appeared to work correctly.

The clean upstream branch has not itself been compiled or tested; run upstream CI before merging. The test build used a different application identity, so the normal upstream identity and release integration require their own verification.

Suggested checks:

```sh
./gradlew ktlintCheck lintDebug testDebugUnitTest
./gradlew assembleRelease lintRelease
```

Tests added or extended cover account identity and scoping, preferences round-trip and legacy compatibility, backup, pre-pagination filtering, bank balance coverage, and dialog keyboard ownership.

Manual acceptance checklist: All reproduces the original view; same-bank accounts can be classified and labeled independently; labels survive restarts; combined balance and monthly net are distinct; custom empty selection remains empty; original account history and SMS recognition are unaffected; verify balance masking, dark mode and keyboard editing. Use synthetic or redacted screenshots and test data only.

## Review considerations

- English resources are supplied and the generated translation coverage table is updated; other translations can be contributed separately.
- SMS-reported amounts may have different update dates; the summary must not be treated as a real-time bank enquiry.
- The original reporting semantics for transfers remain unchanged, even if a transfer crosses the selected scope boundary.
- Settings exports can contain user-selected labels and masked account identifiers; treat exports as private.
- The maintainer may prefer to split or revise the feature as part of upstream review.
