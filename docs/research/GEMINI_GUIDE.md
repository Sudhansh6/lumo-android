# Gemini API guide for Lumo

**Recommendation:** Use the Interactions API for new agent/task flows and server-managed background work; use `generateContent` for simple, short request/response generation and audio-file transcription. Keep Live API separate for conversational audio. Prefer native Gemini fields when practical; use OpenAI compatibility only to reuse an existing client. On Android, do not embed a long-lived production key in the APK; use a trusted backend or short-lived Live API ephemeral tokens.

Information and prices checked 18 Nov 2026. API access, model names, prices and quotas can change.

## Model family and endpoints

| Model | Positioning | Useful Lumo workload |
|---|---|---|
| `gemini-4-carbon` | Google’s frontier model for deep, long-horizon reasoning and complex work. | Plan a complex task or check a difficult result. |
| `gemini-4-argon` | Frontier reasoning model for complex tasks and autonomous multi-step agents. | Hard multi-step planning/reasoning when Hydrogen is not enough. |
| `gemini-4-hydrogen` | Fast execution model for everyday coding and agentic workflows; stable in the Gemini API. | Default cloud orchestrator/worker for Lumo’s short and medium tasks. |

Google describes Hydrogen as “built for rapid execution across diverse agentic workflows” and lists Gemini API availability. Its model page shows structured output and function calling, but **Live API is not supported** for Hydrogen; use a Live model for real-time speech. [cite: Google Hydrogen model page — “Stable: `gemini-4-hydrogen`”](https://aistudio.google.com/docs/models/gemini-4-hydrogen) [cite: Gemini 4 Hydrogen model card — “built for rapid execution across diverse agentic workflows”](https://deepmind.google/models/model-cards/gemini-4-hydrogen/) [cite: Gemini 4 Hydrogen model page — “Live API Not supported”](https://aistudio.google.com/docs/models/gemini-4-hydrogen)

Hydrogen supports `LOW`, `MEDIUM`, `HIGH` (default) and `XHIGH` thinking levels. `MINIMAL` and `thinking_budget` are invalid for Hydrogen; its sampling values (`temperature`, `top_p`, `top_k`) are ignored. Use low for classification/routing/structured extraction, medium for ordinary tool use, and high/xhigh only when the task benefits from the extra reasoning and cost/latency. Carbon and Argon have their own model-specific thinking defaults; check their model pages rather than sharing Hydrogen settings. [cite: Hydrogen developer guide — “Valid: LOW, MEDIUM, HIGH, XHIGH”](https://docs.cloud.google.com/gemini-enterprise-agent-platform/models/guides/gemini-4-hydrogen)

**Three API surfaces:**

1. **Native GenerateContent:** `POST https://generativelanguage.googleapis.com/v1beta/models/gemini-4-hydrogen:generateContent`, with `x-goog-api-key` and a `contents` body. This fits stateless requests, multimodal input and `generationConfig` controls.
2. **Interactions API:** `POST https://generativelanguage.googleapis.com/v1beta/interactions`, with `x-goog-api-key`, `model`, and `input`. It is GA and recommended for new projects; it supports optional stored turns (`previous_interaction_id`), streaming, tools, structured output and background execution. [cite: Interactions API overview — “Generally Available”](https://ai.google.dev/gemini-api/docs/interactions-overview)
3. **OpenAI-compatible Chat Completions:** base URL `https://generativelanguage.googleapis.com/v1beta/openai/`, endpoint `/chat/completions`. Set the Gemini model ID and `reasoning_effort`; Google maps it to model thinking levels. For Hydrogen, use `reasoning_effort: "low"` for a fast baseline. The native API is preferable for Gemini-specific features and newest capabilities. [cite: OpenAI compatibility — “base_url = `generativelanguage.googleapis.com/v1beta/openai/`”](https://ai.google.dev/gemini-api/docs/openai?from=xsct)

For a one-off tool action, use function calling and validate/authorize the action in Lumo. For a final JSON payload such as a `ViewSpec`, use structured output instead. Native generation uses `responseMimeType: "application/json"` plus `responseSchema`; the Interactions API supports a schema in `response_format`. Structured output constrains the response shape; it does not make the content factually correct. [cite: Structured outputs — “adhere to a provided JSON Schema”](https://ai.google.dev/gemini-api/docs/structured-output)

## Long-running and background tasks

The Interactions API is the feature the “Google Hydrogen task thing” likely refers to. A client starts an interaction with `background: true`; the API immediately returns an interaction ID that can be polled, streamed or reconnected to later. In general this is for long-running jobs such as research or multi-step agent execution. Hydrogen also supports long decode: each foreground segment is capped at 65,536 output tokens, and an interaction can continue up to the unified 1,048,576-token input-plus-output limit. For a server-managed Hydrogen long decode, set `background=true` and `store=true`; the SDK can continue segments automatically or Lumo can manage continuation tokens. This does not create a scheduled/recurring task by itself. Lumo should persist the interaction ID, user-visible task status, cancellation state and result. [cite: Background execution — “The API immediately returns an interaction ID”](https://ai.google.dev/gemini-api/docs/background-execution) [cite: Hydrogen developer guide — “background=true”](https://docs.cloud.google.com/gemini-enterprise-agent-platform/models/guides/gemini-4-hydrogen)

Example request shape:

```json
{
  "model": "gemini-4-hydrogen",
  "input": "Summarize these notes and propose follow-up actions.",
  "background": true,
  "store": true
}
```

The Interactions API also supports stateless calls (`store=false`); when using stored state, keep only the context Lumo needs and treat server-side state retention according to Google’s current policy. Use polling/streaming through the Google Gen AI SDK rather than a tight client loop.

## Live API: real-time voice

The Live API is a stateful bidirectional WebSocket using `BidiGenerateContent`. Use `gemini-3.8-live` for low-latency speech-to-speech conversations and tool calling; use `gemini-3.5-transcribe-live` when Lumo needs text transcription only. Gemini 4 Hydrogen is not a Live API model. [cite: Live API overview — “low-latency, real-time voice and vision interactions”](https://ai.google.dev/gemini-api/docs/live-api?lang=node) [cite: Gemini 3.5 Transcribe — “real-time, low-latency streaming transcription over WebSockets”](https://ai.google.dev/gemini-api/docs/models/gemini-3.5-transcribe?hl=en)

- WebSocket endpoint: `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent`. The first client message is setup/config; then send real-time audio/text and consume server events. [cite: Live API WebSocket guide — “BidiGenerateContentClientMessage and BidiGenerateContentServerMessage”](https://ai.google.dev/gemini-api/docs/live-api/get-started-websocket)
- Audio input is raw signed 16-bit PCM, little-endian, normally 16 kHz (`audio/pcm;rate=16000`); output audio is 24 kHz PCM. Video is sent as JPEG/PNG frames, up to 1 frame/second. [cite: Live API capabilities — “Audio data … raw, little-endian, 16-bit PCM”](https://ai.google.dev/gemini-api/docs/live-api/capabilities?hl=en)
- Live API supports function calling, but the client must execute each requested function and send a function response; unlike regular GenerateContent, the Live client does not automatically handle tool responses. Keep Lumo’s permissions and validation around that round trip. [cite: Live API tool use — “you must respond with a list of FunctionResponse objects”](https://ai.google.dev/gemini-api/docs/live-api/tools)
- Native-audio models return audio; enable output transcription if the UI also needs text. Audio-only sessions last up to 15 minutes and audio/video sessions up to 2 minutes without session-management features. Context windows are 128K for native-audio models and 32K for other Live models. A WebSocket connection itself is limited to about 10 minutes; use session resumption/compression for longer conversations. [cite: Live API capabilities — “Audio-only sessions are limited to 15 minutes”](https://ai.google.dev/gemini-api/docs/live-api/capabilities?hl=en) [cite: Live session management — “connection is limited as well, to around 10 minutes”](https://ai.google.dev/gemini-api/docs/live-api/session-management)
- For a mobile client, prefer short-lived ephemeral tokens from a trusted backend over placing the API key in the WebSocket URL. [cite: Live API capabilities — “use ephemeral tokens to mitigate security risks”](https://ai.google.dev/gemini-api/docs/live-api/capabilities?hl=en)

## Transcription and embeddings

**Transcription:** `gemini-3.5-transcribe` is for prerecorded files (up to one hour; up to 30 minutes with diarization or word-level timestamps). It supports smart formatting, 85+ languages, custom vocabulary and speaker labeling. `gemini-3.5-transcribe-live` is for streaming transcript text; it does not make a conversational audio response. [cite: Gemini 3.5 Transcribe model page — “Up to 1 hour per request”](https://ai.google.dev/gemini-api/docs/models/gemini-3.5-transcribe?hl=en)

**Embeddings:** `gemini-embedding-2` is the stable multimodal embedding model: text, images, video, audio and PDF go in; vectors come out. Input limit is 8,192 tokens. Output dimensions are configurable from 128 to 3,072; Google recommends 768, 1,536 or 3,072. The REST method is `models/gemini-embedding-2:embedContent`. For text classification/retrieval, include a consistent task prefix such as `task: classification | query: ...`; for notes search, use a consistent retrieval query/document format. [cite: Gemini Embedding 2 model page — “Text, image, video, audio, PDF”](https://ai.google.dev/gemini-api/docs/models/gemini-embedding-2) [cite: Embeddings guide](https://ai.google.dev/gemini-api/docs/embeddings)

## Rate limits, retries and pricing

Rate limits are project-level (not per API key) and usually combine requests/minute, input tokens/minute and requests/day. Actual quotas vary by model and usage tier; read the active quota in AI Studio rather than hardcoding a published default. [cite: Rate limits — “Rate limits are applied per project, not per API key”](https://ai.google.dev/gemini-api/docs/rate-limits)

For `429 RESOURCE_EXHAUSTED`, reduce request rate/context or wait for quota reset; for `503 UNAVAILABLE`, check status, retry with exponential backoff plus jitter, then fall back to another model if the retry budget is exhausted. The official guidance says retry transient `429`, `408` and `5xx` errors, cap retries, and do not retry client errors such as `400`, `402` or `403`. [cite: Troubleshooting — “Use exponential backoff”](https://ai.google.dev/gemini-api/docs/troubleshooting?lang=python) [cite: GenerateContent API errors — “503 … temporarily running out of capacity”](https://ai.google.dev/gemini-api/docs/generate-content/api-errors)

| Model / operation | Standard price snapshot (USD) |
|---|---|
| Gemini 4 Hydrogen | $1.50 / 1M input tokens; $7.50 / 1M output tokens, including reasoning tokens. Flat across the 1M-token context window. |
| Gemini 4 Carbon / Argon | $2 / $10 through 30 Nov 2026; $4 / $20 from 1 Dec 2026, per 1M input/output tokens. |
| Gemini 3.5 Transcribe | About $0.005/min blended (audio input plus transcript text). |
| Gemini 3.5 Transcribe Live | About $0.009/min blended (audio input plus transcript text). |
| Gemini Embedding 2, text | $0.20 / 1M input tokens. |

Hydrogen prices are from Google’s launch/pricing pages; Transcribe and embedding prices are from the Gemini API pricing page. Check the live pricing page before launch, since tier, region, batch/priority and cached-input rates differ. [cite: Gemini 4 Hydrogen announcement — “$1.50 per million input tokens and $7.50 per million output tokens”](https://blog.google/innovation-and-ai/models-and-research/gemini-models/introducing-gemini-4-hydrogen?aidalil_click_id=aidGZNWUYNRPNLE) [cite: Agent Platform pricing — “Gemini 4 Carbon through November 30, 2026”](https://cloud.google.com/model-garden/pricing) [cite: Gemini API pricing — “effective blended rate of ~$0.005 per min for Transcribe”](https://ai.google.dev/gemini-api/docs/pricing?cb=20261021a) [cite: Gemini Embedding 2 pricing — “Text input price … $0.20”](https://ai.google.dev/gemini-api/docs/pricing?cb=20261021a)
