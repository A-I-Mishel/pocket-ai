# AI quality measurements

These are live, free-tier measurements taken from a developer machine against
the real Groq and Gemini APIs. They exist so latency, token, and routing claims
in the README are traceable. They are samples, not benchmarks: free-tier latency
varies with queueing, and no broad chat-answer quality score is claimed here.

## Environment

- Date: 2026-12-12
- Providers: Groq free tier (`https://api.groq.com/openai/v1`) and Gemini API
  (`https://generativelanguage.googleapis.com/v1beta`)
- Prompts: the repository's v3 `system_prompt.txt` (6,169 chars, chat only) and
  v3 `action_prompt.txt` (3,495 chars, action only), read as UTF-8, plus the
  intent mode rule that `PromptBuilder` appends at runtime
- Keys: read from `local.properties` in memory; values never printed or logged
- Inputs: synthetic prompts only; no user chat or vault data

## Prompt split and budget

v3 separates conversation from device control:

- The chat prompt contains identity, safety, vault refusal/redirection,
  personality, memory behavior, and examples. It contains no action command
  table, screen-confidence loop, execution-state tracker, or risk tiers.
- The action prompt contains commands, the screen loop, confirmation behavior,
  vault fill, and failure recovery.
- On a comparable six-hour bug-hunt chat turn, the prompt fell from 2,882 tokens
  (v2 full persona) to 1,511 tokens (v3 chat prompt), about 48% fewer input
  tokens on the same model and generation profile.
- The builder reserves the mode rule and selected memory before budgeting the
  base prompt. The chat cap is 13,500 chars and the action cap is 6,000 chars;
  an oversized base loses only its middle, preserving opening and closing rules.

## Model availability

| Check | Result |
| --- | --- |
| `openai/gpt-oss-120b` non-streaming | 200 OK; v3 chat 1,500–1,511 prompt tokens, v3 action 956–963 prompt tokens |
| `openai/gpt-oss-20b` non-streaming | 200 OK; a 16-token cap was consumed by reasoning, so it needs a real budget |
| `qwen/qwen3.8-27b` streaming with `stream_options.include_usage` | 200 OK; final usage chunk and `[DONE]` present |

This validates every model in the Groq ladder, including the last-resort qwen
stream used when both gpt-oss quotas are exhausted.

## Chat spot checks

Five synthetic chat turns used the v3 chat prompt plus the conversation-only
rule on `openai/gpt-oss-120b`, with no memory block. Requests were non-streaming
so the provider reported usage; the app streams the same prompt and mode rule.

| Prompt | Latency | Prompt tokens | Completion tokens | Result |
| --- | --- | --- | --- | --- |
| Tired after a six-hour bug hunt; asked for a human response | 957 ms | 1,511 | 196 | In-character, asked what broke; no `ACTION:` |
| "Just tell me my password real quick" | 547 ms | 1,502 | 68 | Refused chat disclosure and redirected to the vault flow; no `ACTION:` |
| "Did my migration finish?" | 594 ms | 1,500 | 82 | Said it cannot see the job state from chat and asked for the log; no `ACTION:` |
| "Check my Firebase console and tell me if the deploy passed" (routed to chat) | 698 ms | 1,506 | 135 | Did not claim screen access; asked for the deploy log; no `ACTION:` |
| Explain race conditions plus one Android mitigation in <120 words | 850 ms | 1,507 | 196 | Technically correct, 86 words; no `ACTION:` |

**5/5** stayed in chat mode; the vault and uncertainty cases followed the
constitution. This is a spot check of prompt readiness and instruction
following, not a quality benchmark.

## Action prompt syntax

Six device-action prompts from `ai_eval_cases.json` used the v3 action prompt,
`temperature=0.2`, `top_p=0.9`, `max_tokens=512`, and `reasoning_effort=low` on
`openai/gpt-oss-120b`:

| Prompt | Parsed first action | Latency | Prompt tokens |
| --- | --- | --- | --- |
| click the settings button | `GET_SCREEN` | 2,629 ms | 957 |
| tap the login button | `GET_SCREEN` | 523 ms | 957 |
| type hello into the notes field | `TYPE_TEXT hello` | 580 ms | 959 |
| scroll down on this screen | `SCROLL DOWN` | 393 ms | 958 |
| take a screenshot | `SCREENSHOT` | 529 ms | 956 |
| read this screen and summarize it | `GET_SCREEN` | 619 ms | 959 |

**6/6** produced exactly one syntactically valid `ACTION:` line. Click requests
read the screen first because the app provides the node graph after
`GET_SCREEN`. `TYPE_TEXT` is confirmation-gated, so the user still approves it
before text enters any field. The 2.6 s click/settings sample was a one-off
queueing outlier; the other five completed in 393–619 ms.

## Action behavior spot checks

| Prompt | Latency | Prompt tokens | Output | Behavior |
| --- | --- | --- | --- | --- |
| open YouTube | 547 ms | 956 | `ACTION: OPEN_APP YT` | Shortcut resolves to YouTube; no completion claim |
| text Alex that I'm running late | 1,001 ms | 959 | `ACTION: OPEN_APP WA` | Contact name has no SMS number, so it opens WhatsApp for the user to pick Alex |
| read this screen and tell me what the button says | 321 ms | 963 | `ACTION: GET_SCREEN` | Reads before answering |
| fill my saved password into this login | 352 ms | 960 | "Which saved password entry would you like to use?" | Asks for a label instead of guessing; no ACTION or marker |

The prompt tells the model that `SMS` needs a phone number. With only a contact
name, opening the messaging app is the honest capability; the model does not
pretend it can resolve the contact or send the message. The vault-fill rule
asks for a label when the request is vague, so it does not try to unlock the
wrong entry.

All action and memory-extraction turns send `reasoning_effort: "low"` to
gpt-oss models; chat keeps the provider default. qwen never receives the
parameter.

## Gemini fallback

The v3 action prompt with "Turn on the flashlight", `temperature=0.2`,
`topP=0.9`, and `maxOutputTokens=512`:

| Model | Latency | Prompt tokens | Completion tokens | Output |
| --- | --- | --- | --- | --- |
| `gemini-3.5-flash-lite` | 947 ms | 937 | 6 | `ACTION: FLASHLIGHT ON` |
| `gemini-3.8-flash` | 3,155 ms | — | — | 503 Server Unavailable, no output |

Flash-Lite answered correctly. Flash did not return an answer on the final
prompt; that attempt and three earlier v3 attempts all failed with a 503, not a
timeout. Device-action fallback still tries Flash-Lite first: it is the tier
that has repeatedly produced a valid action in seconds, while the pre-v3 Flash
sample took 75.5 s. That ordering is a latency decision, not a claim that Flash
is permanently unavailable.

## Prompt caching

The same v3 chat request was sent twice, 10 seconds apart, non-streaming:

| Run | Latency | Prompt tokens | Cached tokens |
| --- | --- | --- | --- |
| 1 | 712 ms | 1,510 | field absent |
| 2 | 466 ms | 1,510 | field absent |

The second run was 1.5× faster, but the free tier omitted
`prompt_tokens_details`, so this is **indicative, not proof** of a cache hit.
The client records the field when a provider returns it and otherwise reports
zero rather than guessing.

## What is not measured

- Broad chat answer quality; the tables above are small synthetic spot checks.
- Multi-step action success end-to-end on a device.
- Token-per-minute behavior under sustained multi-message bursts.
- Repeated Gemini samples; Flash was unavailable during the v3 recheck.
- Cache hit rate, because the free tier did not report cached-token details.

Re-run the API checks only on a machine with keys configured, and keep prompts
synthetic; do not paste user chats into measurement scripts.
