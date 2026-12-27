# Privacy Policy

**App:** SMS (package `com.dns.sms`)
**Last updated:** 16 December 2026

SMS is a messaging app that you can set as your phone's default SMS app. It sends and receives your text messages
and organises them into folders, reminders, orders and bank balances. **All of this is done on your phone.** We have
no servers, no accounts, no ads and no analytics of our own, and we never sell or share your data. (Google's ML Kit
library, used for on-device AI, may send anonymous usage statistics to Google: see [On-device AI](#on-device-ai).)

## What the app accesses and why

| Data / permission | Why | Where it goes |
|---|---|---|
| SMS messages (read, send, receive) | To work as your default SMS app: show conversations, send and receive messages, notifications, and organise messages into folders, reminders, orders and balances. | Stays on your phone. Messages remain in Android's own message store. |
| Contacts (optional) | To show names and photos instead of numbers, and to search contacts when writing a message. | Read on your phone only; never copied or uploaded. |
| Phone state (optional, dual-SIM phones) | To list your SIM cards so you can choose which SIM sends a message. | Used on your phone only. |
| Notifications | To tell you about new messages, one-time codes and reminders. | On your phone. |
| Alarms | To send scheduled messages and show reminders on time. | On your phone. |
| Fingerprint / face / screen lock | To unlock the Finance screen. | Handled by Android; the app never sees your biometrics. |
| Internet | For the optional Google Drive backup you turn on yourself, and by Google's ML Kit library, which may send anonymous usage and performance statistics (never message content) to Google. | See [Backup](#backup-optional) and [On-device AI](#on-device-ai). |

## Data the app creates

The app keeps a small index on your phone: folder choices, stars, pins, drafts, parsed balances, reminders and
orders, scheduled messages, and the senders you marked "Not spam" or reported as spam. It is stored in an
**encrypted database** whose key is protected by the Android Keystore. Balances are hidden until you unlock them
with your fingerprint, face or screen lock.

## Backup (optional)

If you choose a Google account in **Settings → Backup & restore**, the app saves a backup to that account's private
Google Drive app folder (`drive.appdata`; the app cannot see your other Drive files). The backup is **encrypted on
your phone before upload** (AES-256-GCM). The key is kept on your phone and in Google's end-to-end encrypted Block
Store, protected by your screen lock, so neither we nor Google can read the backup. You can delete the backup from
the app at any time.

## On-device AI

On phones that support it, the app asks Android's built-in Gemini Nano (Android AICore) to sort messages the app's
rules can't decide, spot possible scams, read bills and trips the app missed, and suggest short replies. This runs
entirely on your phone: **message text is never sent to us or to Google.** Turning off or removing AICore makes the
app use only its own on-phone rules.

Google's ML Kit library, through which the app talks to AICore, may send anonymous statistics to Google about how
the feature is used (for example which feature ran, how long it took, and error codes). These statistics do not
contain message text, phone numbers or contacts.

## What we do not do

- No advertising, tracking or profiling, and no analytics of our own (ML Kit's anonymous usage statistics are
  described above).
- No selling, renting or sharing of messages or any personal data.
- No message content in logs. The app does not upload crash reports. If the app crashes, a short technical log
  (error type and code location, *without* message text) is kept on your phone; it is only sent if you tap
  **Share crash log** in **Settings → About** and choose where to send it.
- Links in messages never open by themselves; the full address is shown first.

## Your choices and deleting data

- Switch to another SMS app at any time; this app then stops reading or sending messages.
- **Settings → Message rules** can delete old one-time codes, promotions and blocked messages (off by default).
- To remove everything the app created on your phone, open **Android Settings → Apps → SMS → Storage → Clear
  storage**. Your SMS remain in Android's message store unless you delete them.
- Uninstalling the app removes its data from your phone. Delete the Drive backup from the app first if you want that
  removed too.
- To stop the app's access to your Google Drive, remove it under **Google Account → Security → Third-party apps
  with account access**.

## Security

Messages stay in Android's protected message store. The app's own data is in an encrypted database, backups are
encrypted before they leave the phone, and network connections use HTTPS with certificate pinning.

## Children

The app is not directed at children under 13 and does not knowingly collect data from them.

## Changes

If this policy changes, the new version will be posted here with a new date.

## Contact

Questions or requests: use the developer contact address shown on the app's Google Play page.
