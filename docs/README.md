# SMS

An Android SMS app that keeps your messages organised, on your phone. Set it as the default SMS app and it sorts
conversations into folders, turns bills, trips and deliveries into reminders, shows bank balances behind a lock,
and warns you about scam links. Everything runs on the device: there are no servers, accounts or ads.

- Package: `com.dns.sms`
- Android 11 (API 30) and newer
- Version: see [`version.properties`](../version.properties)

## Features

**Messages**
- Personal, Transactions and Promotions folders, sorted by on-device rules plus a small model that learns from
  your own "Move to" corrections. Starred, Archived, Blocked and Spam lists.
- Spam only holds senders *you* reported. "Not spam" moves a conversation back to its folder. Saved contacts are
  never put in Spam.
- One-time codes: a code notification with Copy and Delete; copied codes are hidden from the clipboard preview and
  cleared after 60 seconds.
- Scheduled messages, dual-SIM sending, quick replies, smart replies (Gemini Nano where available), search,
  pinned conversations, drafts and swipe actions.
- Links never open by themselves: the real address is shown first, and risky links (look-alike domains, IP
  addresses, hidden characters) get a warning.

**Reminders and orders**
- Bills, trains, flights, buses, movies and hotel stays found in SMS become reminder cards with notifications.
- Train tickets: waiting-list status in red, confirmed in green, tap the PNR to copy it, and SMS shortcuts to the
  railway's 139 / Coach Mitra services (PNR status, train running status, on-coach services).
- Deliveries are grouped into an Orders list.

**Finance**
- Bank and wallet balances and card dues read from bank SMS (only from registered bank sender IDs).
- Hidden until you unlock with fingerprint, face or screen lock; the screen can't be captured.

**Privacy and security**
- Encrypted database (SQLCipher, key protected by the Android Keystore).
- Optional Google Drive backup, encrypted on the phone (AES-256-GCM) before upload, stored in Drive's private app
  folder.
- See the [Privacy Policy](privacy-policy.md) and [Terms of Service](terms-of-service.md).

## Building

Requirements: Android SDK (API 37.1 platform), and internet access the first time (Gradle downloads JDK 21 and
the dependencies itself).

```bash
./gradlew assembleDebug          # debug APK: app/build/outputs/apk/debug/
./gradlew testDebugUnitTest      # unit tests
./gradlew lintDebug              # lint
./gradlew assembleRelease        # release APK (R8); checkReleaseSize keeps it under 8 MB
```

**Release signing** comes from environment variables (never from files in the repo):
`SMS_KEYSTORE_FILE`, `SMS_KEYSTORE_PASSWORD`, `SMS_KEY_ALIAS`, `SMS_KEY_PASSWORD`. Without them the release APK
is built unsigned.

**Dependency verification** is on: every downloaded file must match a checksum in
`gradle/verification-metadata.xml`. After changing a dependency, run:

```bash
tools/update-verification-metadata.sh
```

It downloads everything again into an empty Gradle cache, the same way CI does. Platform-specific files that a
Mac doesn't download (for example the Linux `aapt2` jar used by GitHub's builds) have to be added by hand; the
script keeps existing ones.

**IDE:** the project uses Android Gradle plugin 9.1.0, the newest version IntelliJ IDEA's Android support can
sync. Android Studio works too.

## Google Drive backup setup

Drive backup needs an **Android OAuth client** in Google Cloud Console for each signing key you install with:

1. Enable the **Google Drive API**.
2. Configure the OAuth consent screen and add the `https://www.googleapis.com/auth/drive.appdata` scope (add test
   users while the app is in Testing).
3. Create an **Android** client with package `com.dns.sms` and the SHA-1 of the signing key: the debug key, your
   upload key, and the Play app signing key are each a separate client.

Without it the app shows "this app build isn't registered with Google yet".

## Continuous integration (`.github/workflows`)

| Workflow | What it does |
|---|---|
| `ci.yml` | Unit tests, lint and builds on every push and pull request |
| `branch-builds.yml` | Ready-to-install APK and Play bundle for each push to `develop` / `master` |
| `release.yml` | Signed release for a `vX.Y.Z` tag |
| `bump-version.yml` | Raises `versionName` / `versionCode` |
| `security.yml` | Dependency graph, dependency review, and OSV scan of the libraries that ship in the app |
| `codeql.yml` | CodeQL code scanning |
| `dependabot-verification.yml` | Refreshes checksums for Dependabot updates |

All actions are pinned to commit hashes; Dependabot keeps them current.

## Project layout

```
app/src/main/java/com/dns/sms/
  receive/, send/       SMS in and out (default SMS app entry points)
  sms/                  Android message store, contacts, SIMs, block list
  classify/             Folder rules, on-device model, Gemini Nano helpers
  parse/                Reminder, order, train and bank SMS parsers
  reminders/, scheduled/  Alarms and notifications for reminders and scheduled messages
  notify/               Message notifications
  security/             Link risk, spam checks, sensitive text
  backup/, work/        Encrypted Drive backup and background jobs
  data/                 Encrypted Room database
  ui/                   Jetpack Compose screens
docs/                   This README, privacy policy and terms (also served on GitHub Pages)
tools/                  Developer scripts
```
