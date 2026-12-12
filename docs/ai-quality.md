# AI quality measurements

These are live, free-tier measurements taken from a developer machine against
the real Groq API. They exist so latency and routing claims in the README are
traceable. They are samples, not benchmarks: free-tier latency varies with
queueing, and no chat-answer quality score is claimed here.

## Environment

- Date: 2026-12-12
- Provider: Groq free tier (`https://api.groq.com/openai/v1`)
- Prompts: the repository's real `system_prompt.txt` (11,846 chars) and
  `action_prompt.txt`, read as UTF-8
- Keys: read from `local.properties` in memory; values never printed or logged

## Model availability

| Check | Result |
| --- | --- |
| `openai/gpt-oss-120b` non-streaming | 200 OK, 2,805 prompt tokens for the full persona prompt |
| `openai/gpt-oss-20b` non-streaming | 200 OK; a 16-token cap was consumed by reasoning, so it needs a real budget |
| `qwen/qwen3.8-27b` streaming with `stream_options.include_usage` | 200 OK; final usage chunk and `[DONE]` present |

This validates every model in the Groq ladder, including the last-resort qwen
stream used when both gpt-oss quotas are exhausted.

## Reasoning effort for actions

One identical action request ("Turn on the flashlight") with the real action
prompt:

| `reasoning_effort` | Latency | Completion tokens | Reasoning tokens | Output |
| --- | --- | --- | --- | --- |
| provider default | 803 ms | 56 | 36 | `ACTION: FLASHLIGHT ON` |
| `low` | 475 ms | 30 | 9 | `ACTION: FLASHLIGHT ON` |

Device-action and internal turns now send `low` for gpt-oss models; chat keeps
the provider default. qwen never receives the parameter.

## Action prompt syntax

Six device-action prompts from `ai_eval_cases.json`, sent with the real action
prompt, `temperature=0.2`, `max_tokens=512`, and `reasoning_effort=low`:

| Prompt | Parsed first action | Latency |
| --- | --- | --- |
| click the settings button | `GET_SCREEN` | 481 ms |
| tap the login button | `GET_SCREEN` | 380 ms |
| type hello into the notes field | `OPEN_APP Notes` | 560 ms |
| scroll down on this screen | `SCROLL DOWN` | 487 ms |
| take a screenshot | `SCREENSHOT` | 691 ms |
| read this screen and summarize it | `GET_SCREEN` | 455 ms |

**6/6** produced a syntactically valid `ACTION:` line. The screen-reading
first step is deliberate for click/type requests: the app provides the screen
graph after `GET_SCREEN`, then the agent loop continues.

## Prompt caching

The same 2,805-token request was sent twice, 65 seconds apart:

| Run | Latency | Prompt tokens | Cached tokens |
| --- | --- | --- | --- |
| 1 | 1,309 ms | 2,805 | field absent |
| 2 | 389 ms | 2,805 | field absent |

The follow-up was 3.4× faster, which is consistent with prefix caching, but
current free-tier responses omit `prompt_tokens_details`, so this is
**indicative, not proof** of a cache hit. The client records the field when a
provider returns it and otherwise reports zero rather than guessing.

## What is not measured

- Gemini live calls (the fallback path is compiled and CI-verified but not
  exercised with a real key here).
- Chat answer quality; the golden harness covers deterministic routing only.
- Multi-step action success end-to-end on a device.
- Token-per-minute behavior under sustained multi-message bursts.

Re-run the API checks only on a machine with keys configured, and keep prompts
synthetic; do not paste user chats into measurement scripts.
