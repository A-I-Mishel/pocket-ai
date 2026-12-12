# Pocket AI

An Android AI assistant with chat, an encrypted local vault, and optional
cross-app automation. Built with Kotlin, Jetpack Compose, and Firebase
Authentication.

## Requirements

- Android Studio (or JDK 17) and Android SDK 36
- An Android device or emulator running Android 8.0 (API 26) or newer

## Configure

API keys and signing secrets are read from `local.properties` and are never
committed to source control.

```properties
# local.properties
sdk.dir=C\:\\path\\to\\Android\\Sdk

GROQ_API_KEY=...
GEMINI_API_KEY=...
GEMINI_API_KEY_2=...
GEMINI_API_KEY_3=...
GEMINI_API_KEY_4=...
```

Firebase Authentication is configured by `app/google-services.json`. The app
does not use Firestore, Storage, or any Pocket-owned backend; chat, memory,
moods, and the vault stay on the device.

### Release signing (optional)

Add the following to `local.properties` to produce a signed release build:

```properties
RELEASE_STORE_FILE=keystore/release.jks
RELEASE_STORE_PASSWORD=...
RELEASE_KEY_ALIAS=...
RELEASE_KEY_PASSWORD=...
```

Without these, `assembleRelease` still succeeds but emits an unsigned APK.

## Build and test

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:connectedDebugAndroidTest
.\gradlew.bat :app:lintDebug
.\gradlew.bat :app:assembleRelease
.\gradlew.bat :app:bundleRelease
```

The release build enables R8 and resource shrinking. Current release APK is
about 5.8 MiB. GitHub Actions (`.github/workflows/android.yml`) runs lint,
unit tests, connected tests, and the release bundle on every push.

## AI pipeline

Pocket separates conversation from device control:

- **Chat turns** use the chat-only `assets/system_prompt.txt` (6,169 chars:
  constitution, safety, personality, memory, examples), stream tokens as they
  arrive (Groq primary, Gemini fallback including vision), and contain no device
  commands or execution loop. Live v3 sample: 1,500–1,511 prompt tokens,
  547–957 ms, zero `ACTION:` lines across five synthetic turns.
- **Device-action turns** use the shorter `assets/action_prompt.txt` (3,495
  chars: commands, screen loop, confirmation, vault fill, failure recovery),
  lower temperature (0.20), a 512-token output cap, and at most four agent
  steps. Live v3 sample: 956–963 prompt tokens, 321–2,629 ms, 9/9 valid
  `ACTION:` lines. A vague vault-fill request asked which entry to use instead
  of guessing. Advertised shortcuts (`YT`, `WA`, …) are expanded before the
  launcher resolves the package.
- Internal memory extraction uses temperature 0.10 and a 384-token cap.
- Chat turns use a free-tier ladder: `openai/gpt-oss-120b` →
  `openai/gpt-oss-20b` → `qwen/qwen3.8-27b`, then Gemini Flash → Flash-Lite.
  Device actions use the two gpt-oss models before Gemini's real function
  calling, and try Flash-Lite before Flash (the final v3 Lite sample took 0.9s;
  an earlier Flash sample took 75.5s). Each Groq model has its own free quota.
- A 429 marks only that model/key as cooling down and falls over immediately;
  the app never sleeps through a provider `Retry-After`. Timeouts are bounded
  (60s per Groq call, 30s per completion, 75s per Gemini attempt, 100s total
  Gemini fallback), and the final message reports the actual cooldown.
- Prompt caching benefits from the stable persona/action prefix first, with
  dynamic memory and summaries appended after it. The client records Groq's
  cached-token detail when the API returns it. The final v3 sample omitted that
  field; one repeated prompt was 1.5× faster, which is only suggestive, so cache
  benefit is not claimed.
- Chat instructions reserve the mode rule and selected memory before budgeting
  the base prompt, so the full 6,169-char chat prompt is normally sent whole. An
  oversized base loses only its middle (head and tail are kept), and the chat
  cap is 13,500 chars.
- Device-action and memory-extraction turns send `reasoning_effort: "low"` to
  gpt-oss models (qwen is excluded; chat keeps the provider default). The v3
  action spot checks in `docs/ai-quality.md` used `low` and produced valid
  actions in 321–2,629 ms, with one 2.6 s queueing outlier.
- Gemini fallback receives only the tool subset routed for the request and
  caches model clients per model, key, intent, and tool set (replacing entries
  when dynamic instructions change, rather than leaking one model per turn).
- Context is budgeted per section (7,500 estimated input tokens total):
  recent turns verbatim within a 1,600-token history budget, older turns in
  the lookback window as an extractive digest appended to the instructions,
  and long current prompts truncated while preserving the user's request at
  the tail. Memory injection selects only query-relevant facts/rules (plus
  recent moods for chat).
- Screen reads return a compact graph (`[n7] Button "Send" viewId=…`) with
  stable snapshot IDs; taps prefer `CLICK_NODE <id>` (confirmation-gated like
  other taps) over coordinates.
- Local AI telemetry records provider, model, intent, timings, token counts,
  fallback, and tool success only — never message or screen content. Groq usage
  and Gemini `usageMetadata` are used when reported, with local estimates as a
  fallback. Debug builds log the aggregate summary under the `PocketAI` logcat
  tag, so token usage, first-token latency, and cache fields (when the provider
  returns them) can be checked on a device without exposing prompts.

Action and tool paths remain non-streaming so tool results and confirmations
can be validated before anything is shown as completed. Streaming is limited to
conversation turns, which never expose device tools; if a Groq or Gemini stream
breaks after text is visible, the turn stops instead of replaying it.

### AI routing evaluation

`app/src/test/resources/ai_eval_cases.json` is the v1 golden dataset (56
routing cases + 13 confirmation-policy cases). `AiEvalHarnessTest` scores
intent classification, tool-subset routing, local command matching, prompt
mode/caps, and confirmation policy, enforces thresholds in CI, and writes
`build/reports/ai-eval/ai-eval-report.{json,md}`. Current v1 result: **1.000**
on every metric. This evaluates the deterministic routing layer only; live
Groq/Gemini answer quality still needs a separate secret-aware evaluation
with real API keys.

## Privacy and security

- Accessibility and "display over other apps" are optional; chat works
  without them.
- Screen text is read only while the accessibility service is enabled, and
  only to carry out requests you make. It is never stored.
- Sensitive apps (banking, password managers, system settings) are excluded
  from screen reading.
- Chat history, memory, moods, and the vault are encrypted at
  rest. Android backups are disabled.
- Calls, SMS, links, taps, typing, and calendar changes require explicit
  confirmation before execution.
- Vault control markers are app-internal lines: they are parsed even after a
  short narration, never rendered in chat, and still require biometric or
  device-credential authentication before any secret is used.
- Chats and attachments are sent to Groq and Google Gemini to generate
  responses. No data is synced to a Pocket server.
- Crash reports go to Firebase Crashlytics (device diagnostics only; no chat
  content or vault data). Full details: [`docs/privacy-policy.md`](docs/privacy-policy.md).
- Signing out keeps the encrypted vault on the device. Deleting the account
  removes the Firebase account and wipes all local Pocket data, including the
  vault.
