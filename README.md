# SiftMS

**SiftMS** is a fast, privacy-first, 100% offline Android SMS app built with **Jetpack Compose**, **Material 3**, and **on-device SQLite FTS4**. It pairs a clean default messaging experience with deterministic local transaction parsing, full-text search, and spending/hygiene insights—with **no ads, no analytics, and no `INTERNET` permission**.

---

## Features

### Messaging & Default SMS Handler
- **Default SMS & MMS receiver** (`ROLE_SMS`) with `SingleTop` deep-link handling for `sms:`, `smsto:`, `mms:`, and `mmsto:` intents (including multi-recipient and pre-filled `?body=` links).
- **Respond-via-Message service** (`HeadlessSmsSendService`) for quick replies from incoming calls.
- **Dual-SIM support** with a per-thread SIM switcher when multiple active SIMs are available (`READ_PHONE_STATE`).
- **Multipart SMS & draft persistence** preserving unsent drafts per conversation and restoring text if sending fails.
- **Rich chat threads** with chronological day section headers (`Today`, `Yesterday`, `MMM d, yyyy`), clickable phone helplines, and one-tap **Copy OTP** chips.

### Smart Notifications
- Per-thread `MessagingStyle` notifications with inline **Reply**, **Mark as read**, and automatic **Copy \<OTP\>** actions.
- Per-sender notification muting directly from chat headers or Insights.

### Offline FTS4 Search & Filtering
- Indexed local SQLite FTS4 search (`SmsIndexDatabase` / `SmsIndexRepository`) matching message text, sender IDs, and saved contact names without blocking cold launch.
- Quick category filters on the inbox: **All**, **Unread**, **Transactions**, **OTPs**, and **Promos**.

### On-Device Insights & Inbox Hygiene
- **Zero-MB deterministic SMS parser** (`SmsParser`) tuned for Indian bank/card/UPI formats and TRAI sender headers (`-P` Promotional, `-T` Transactional, `-S` Service, `-G` Government).
- **Spend Overview**: Total debits vs. credits, fair elapsed-period trend comparison (`This Month`, `Last 3 Months`, `All Time`), payment-rail breakdown (`UPI`, `Credit Card`, `Debit Card`, `Bank Transfer`), and top merchants with drill-down views.
- **Recurring & Bills**: Tracks recurring mandates/EMIs and upcoming statement bill reminders using the latest billed amount and due date.
- **Inbox Hygiene & Cleanup**: Visual breakdown of `-P` / `-T` / `-S` / `-G` messages, top promotional senders with one-tap mute/unmute, one-tap cleanup for expired (>24h) OTPs (with preview) and muted promos, plus local **CSV transaction export**.
- **Link Safety Checks**: Detects URLs (`https://`, shorteners, bare domains including `.in` / `.bank.in` / `.gov`) and shows a confirmation warning dialog before opening HTTP or shortened links in a browser.

---

## Tech Stack & Requirements

- **Language**: Kotlin
- **UI**: Jetpack Compose + Material 3
- **Storage / Search**: Android `Telephony.Sms` ContentProvider + local SQLite FTS4 (`SmsIndexDatabase`)
- **SDK**: `minSdk 26` (Android 8.0) · `compileSdk 34` · `targetSdk 34`
- **Testing**: JUnit 4, Robolectric, `kotlinx-coroutines-test`, Compose UI Test (`app/src/test/`)

---

## Project Structure

```text
app/src/main/java/com/example/androidsmsapp/
├── MainActivity.kt               # Navigation shell, RoleManager default-SMS onboarding, permissions
├── SmsViewModel.kt               # StateFlows for inbox, chat drafts, FTS search, insights, & drill-downs
├── ConversationListScreen.kt     # Inbox list, search overlay, category filters, scroll restoration
├── ChatScreen.kt                 # Thread bubbles, day headers, dual-SIM composer, OTP/URL/phone actions
├── InsightsScreen.kt             # Spend overview, TRAI hygiene, recurring bills, cleanup dialogs, drill-down
├── SmsRepository.kt              # ContentProvider queries, progressive snapshot loading, multipart SMS send
├── SmsIndexDatabase.kt           # SQLiteOpenHelper schema (messages, messages_fts FTS4, muted_senders)
├── SmsIndexRepository.kt         # Batch sync, FTS4 search, Insights aggregations, CSV export, cleanup
├── SmsParser.kt                  # Deterministic INR transaction, rail, merchant, OTP, bill, TRAI parser
├── SmsTextLinks.kt               # Safe URL & phone entity extractor
├── SmsIntentParser.kt            # External sms:/smsto: & notification deep-link parser
├── ContactUtils.kt               # Preloaded contact cache, phone equivalence, contact-name lookup
├── NotificationHelper.kt         # Channel setup & MessagingStyle notifications with inline actions
├── NotificationActionReceiver.kt # BroadcastReceiver for Mark-as-Read, Copy OTP, and Direct Reply
├── SmsReceiver.kt                # SMS_DELIVER BroadcastReceiver & real-time FTS index ingestion
├── HeadlessSmsSendService.kt     # ACTION_RESPOND_VIA_MESSAGE background SMS sender
├── MmsReceiver.kt                # WAP_PUSH_DELIVER stub required for default SMS role eligibility
└── Theme.kt                      # Material 3 light/dark theme setup
```

---

## Building & Testing

### Build Debug & Release APKs
```bash
./gradlew assembleDebug assembleRelease
```

### Run Unit & Robolectric UI Tests
```bash
./gradlew testDebugUnitTest
```

### Compile Android Instrumentation Tests
```bash
./gradlew compileDebugAndroidTestKotlin
```

---

## Versioning & CI Releases

App versioning uses Semantic Versioning (`MAJOR.MINOR.PATCH`) configured in `version.properties`:

```properties
VERSION_MAJOR=1
VERSION_MINOR=2
VERSION_PATCH=0
```

- **Local builds** use `<MAJOR>.<MINOR>.<PATCH>` (with `versionCode = 1`).
- **CI builds** (`.github/workflows/release.yml` on `main` pushes) automatically set `versionCode = GITHUB_RUN_NUMBER`, `versionName = "<MAJOR>.<MINOR>.<PATCH>+build.<GITHUB_RUN_NUMBER>"`, build `app-debug.apk`, and publish a GitHub Release titled `v<MAJOR>.<MINOR>.<PATCH> (Build #<GITHUB_RUN_NUMBER>)` with auto-generated release notes.
