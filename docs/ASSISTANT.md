# Interpreter Assistant — v0.7.0 experiment

## Interaction
- Six primary tabs: translation, interpreting, remote input, assistant, history, glossary.
- Adaptive conversation: opt-in assistance considers finalized recent partner-language utterances, with a debounced suggestion. Tap the proposal to append an AI-marked bilingual segment; dismiss without recording. The quick input field also supports explicit polishing.
- Delegated conversation: enter a task before interacting, optionally save it as a local memory. A fixed intervention header provides edit and takeover; switch to adaptive without deleting the transcript. Leaving the interpreting page or backgrounding pauses delegation. Returning requires explicit reactivation. The current task stays in memory for the activity lifetime; saved tasks can be resumed after relaunch.
- First experiment is **confirmation-only**. AI cannot invoke TTS directly. Adopt a suggestion, then use its speaker action to read the translated text. The actual playback result is not recorded separately.
- Private assistant: independent local chat, fixed input row, memory list and editing, AI memory proposals with explicit confirmation, and use a private response as a draft task. Private conversation never automatically joins the public transcript.

## Engine and memory
AssistantEngine.kt implements bounded OpenAI-compatible function calling with the existing configured HTTPS API. Independent workers for live and private requests; explicit cancellation and request identity checks. Max four model rounds, six tool calls per response, bounded response size. No general-purpose tool execution, no automatic speech, no mutation from a worker.
- search_memory: keyword/CJK bigram lookup, maximum six records.
- search_conversations: topic or saved task ID, available only in private mode when user enables archive lookup; bounded excerpts.
- propose_memory_change: validated create/update/delete proposal; exact ID and revision for modifying existing records, user applies locally. Optimistic revision check avoids stale overwrite.
- suggest_reply: bounded bilingual suggestion; user adoption required.
SQLite app-private memory database, kinds 背景/事件/事项, source label, modification time, revision; up to 500 records and 100 private messages. The SQLite content is not separately encrypted; app backup is disabled. Deleting a memory does not erase existing chat/transcript sources. Task ID links sessions started under a saved task; optionally include up to three related prior conversation summaries or excerpts when memory use in interpreting is enabled. No automatic extraction or conflict resolution beyond revision checks. No cloud sync or embeddings.

## Privacy and lifecycle
The live assistant is disabled by default; enable with explicit disclosure, or explicitly request polish/delegation. Relevant memory/linked historical context in interpreting and archive search in private chat are opt-in toggles (not persisted). Private chat sends recent private messages and allows relevant memory retrieval through the configured API. Transcripts and tool data are untrusted context; no unrestricted tool dispatch. Suggestions are invalidated on relevant context changes, page changes and backgrounding; no late TTS. Ordinary ASR/translation remains independent.

## Verification
Android debug ARM64 build and 45 JVM tests (37 policy, 4 remote-input, 4 memory retrieval) pass. No attached Android device; actual SQLite persistence, API function-calling compatibility, UI layout, ASR coexistence and TTS runtime need field testing. No new production release. Existing v0.6.29 release remains baseline.
