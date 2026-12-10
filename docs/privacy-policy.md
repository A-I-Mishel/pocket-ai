<!--
  PRIVACY POLICY DRAFT FOR POCKET AI

  Before publishing: replace the [bracketed] items, publish this file at a
  public URL (e.g. GitHub Pages), and use that URL in Play Console and in
  the app. Keep the in-app Privacy settings text consistent with this policy.
-->

# Pocket AI Privacy Policy

Effective date: [TODO: date]
Contact: [TODO: privacy contact email]

Pocket AI ("Pocket") is an Android assistant. This policy explains what data
Pocket processes, where it goes, and how to delete it.

## Summary

- Pocket has no server of its own. Your chats, memory, moods, screen history,
  and vault stay encrypted on your device.
- Pocket does not sell personal data, and does not sync your content to a
  Pocket cloud account. (Firestore and cloud storage are not used.)
- To answer you, the text and attachments you submit are sent to the AI
  providers listed below.
- Screen capture and automation permissions are optional. Chat works without
  them.

## Data we process

### Account

- Email address, used only for sign-in through Firebase Authentication
  (Google). Passwords are handled by Firebase, never by Pocket.
- Optional email verification and password-reset messages are sent by
  Firebase.

### On-device data (encrypted at rest)

- Chat history, long-term memory, mood summaries, and the encrypted vault
  (labels, secrets, and security-question hashes) are stored on your device,
  encrypted with Android Keystore-backed keys.
- Android backups are disabled, so this data is not backed up to Google or
  any cloud service.
- Signing out leaves your encrypted vault on the device (still protected by
  device/biometric authentication) but wipes session chat, memory, and screen
  history. Deleting your account removes the Firebase account and wipes all
  local Pocket data, including the vault.

### Screen memory (opt-in, off by default)

- If you enable Screen memory, recent screen text is stored encrypted on your
  device (at most 500 entries, no older than 7 days) so Pocket can search your
  history.
- Captured text is sent to Google's Gemini embedding API to build the local
  search index. Embeddings themselves are numeric and cannot be reversed
  into text.
- Password fields and sensitive apps — password managers, banking apps, and
  system settings — are never captured.
- Turning Screen memory off deletes what was recorded.

### Content you submit to AI providers

- Messages, attached images/documents, and relevant memory/context you
  approve are sent to:
  - Groq — chat completions
  - Google Gemini — chat completions, vision, and embeddings
- These providers process the content to generate responses and embeddings
  under their own policies. Pocket does not send ephemeral vault content
  (decrypted secrets or vault challenges) to any AI model.
- When Pocket needs to act on screen content (tap, type, scroll, read), it
  reads the current screen only while the accessibility service is enabled
  and only to carry out requests you make. Risky actions (calls, SMS, links,
  taps, typing, clipboard paste, calendar changes) always require your
  explicit confirmation first.

### Crash diagnostics

- Firebase Crashlytics (Google) collects crash reports and basic device
  diagnostics (device model, OS version, app version) so faults can be fixed.
  Crash reports do not include your chat content or vault entries.

## Permissions and why

| Permission | Purpose |
|---|---|
| Accessibility service (optional) | Read screen text and perform taps, scrolling, and typing you request, in other apps. |
| Display over other apps (optional) | Show the Pocket floating bubble. |
| Camera | Photo attachments and flashlight toggle. Never recorded without your action. |
| Notifications | Guardian alerts and permission prompts. |
| Biometric | Unlock the vault. |
| Internet | AI providers, Firebase Authentication, and crash reporting. |
| Set alarm | Alarm actions you request. |

## Retention and deletion

- On-device data stays until you delete it, sign out (session data), delete
  your account (everything), or uninstall the app.
- Screen memory auto-expires (500 entries / 7 days) and can be wiped anytime
  from Privacy settings.
- AI-provider copies are governed by those providers' retention policies.
- To delete your account: Privacy settings → Delete account. This erases the
  Firebase account and all local Pocket data on the device and cannot be
  undone.

## Security

- Data at rest is encrypted with per-domain Android Keystore keys.
- Vault security answers use salted PBKDF2-HMAC-SHA256 (210,000 iterations).
- Network traffic is HTTPS only; cleartext traffic is disabled.
- Pocket never logs message content, vault data, screen text, or API keys.

## Children

Pocket is not directed at children under 13 (or the minimum age in your
jurisdiction) and does not knowingly collect their data.

## Changes

Material changes to this policy will be reflected here with a new effective
date. The version in the app's Privacy settings summarises the same practices.

## Contact

[TODO: privacy contact email / postal address if required]
