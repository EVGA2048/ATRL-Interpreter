# Interpreter Assistant — v0.7.0 experiment

## Interaction
- Four tabs: 翻译 (standalone text and camera translation, remote input), 对话 (continuous bidirectional translation), 助手 (private assistant), 资料库 (history and glossary).
- The conversation is an independent translation workflow. Live AI assistance, polishing, delegated conversations, their entry points and automatic requests have been removed. Existing records and memory data remain readable.
- A Spotify-inspired compact control surface holds keyboard input, automatic reading, play/pause, recognition options and end session. Pause releases the microphone, drains pending recognition/translation, and preserves the session ID and transcript. Resume continues the same session. End finalizes the session. The mini-player across tabs offers the same pause/resume operation.
- Private assistant: independent chat, memory list and editing, confirmed memory proposals and opt-in archive search. Private messages never join the public transcript.
- Network and local modes retain the shared Wi-Fi icon (orange with exclamation mark for local operation). Face-to-face rotation retains the opposed-text icon.

## Engine and memory
AssistantEngine.kt implements bounded OpenAI-compatible function calling with the existing configured HTTPS API. Private request worker with explicit cancellation and request identity checks. Max four model rounds, six tool calls per response, bounded response size. No general-purpose tool execution, no automatic speech, no mutation from a worker.
- search_memory: keyword/CJK bigram lookup, maximum six records.
- `search_private_chat` retrieves earlier messages from the 100 retained locally. The latest 12 are already in the private prompt. Each search returns up to six older messages with roles, in chronological order, with up to 1,000 characters each. Omit the query to page back from the prompt boundary.
- `search_conversations` is available only in private chat when the user enables archive lookup. An empty query returns recent sessions. Topic search covers all saved titles, summaries, original and corrected text, and translations. Exact matches rank first, with keyword and Chinese bigram matching as fallback. Optional saved task and session IDs narrow results. Each page includes up to four sessions with local timestamps, summaries and up to eight numbered lines each. Pass `session_id` and the returned `before` without a query for earlier lines. Both search tools accept a zero-based result offset.
- propose_memory_change: validated create/update/delete proposal; exact ID and revision for modifying existing records, user applies locally. Optimistic revision check avoids stale overwrite.
SQLite app-private memory database, kinds 背景/事件/事项, source label, modification time, revision; up to 500 records and 100 private messages. The SQLite content is not separately encrypted; app backup is disabled. Deleting a memory does not erase existing chat/transcript sources. Historical task IDs and AI-marked messages are retained for archive compatibility; no new delegated sessions are created. No automatic extraction or conflict resolution beyond revision checks. No cloud sync or embeddings.

## Privacy and lifecycle
There are no live assistant requests from the conversation page. Archive search in private chat is opt-in (not persisted). Private chat sends recent private messages and allows relevant memory retrieval through the configured API. Transcripts and tool data are untrusted context; no unrestricted tool dispatch. Ordinary ASR/translation and session summaries remain independent.

## Verification
The prior navigation build installed and launched on VOG-AL00. The simplified conversation build and all 55 JVM tests pass. ADB installation was rejected by the device; interactive pause/resume and visual verification remain pending. No production release; v0.6.29 remains the baseline.
