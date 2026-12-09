# Development log

## 0.7.0 (assistant experiment)

- Build 51: redraw assistant history clock and join the returning arc to its arrow vertex; no conversation or database changes.

- Build 50: independent assistant conversations with history, title search, rename/delete, transactional legacy database migration, persistent last selection, paged message display, shared confirmed memory and bounded per-conversation context.

- Build 49: hide grant balance, persist configurable CNY/USD low-balance thresholds, conditional toolbar wallet warning and foreground balance refresh every two minutes.

- Build 48: center assistant composer text and send button, cloud/local-chip mode icons with distinct unavailable state, searchable flat date-grouped library and compact glossary rows.

- Build 47: retire Vellum and backdrop sampling experiment after device feedback; restore Build 44 solid-color UI, retaining all assistant and conversation improvements. No user data migration or deletion.

- Build 46: subtle pixel-scale paper grain; real in-app backdrop sampling at reduced resolution for conversation controls and assistant composer, separable software blur, measured scrolling insets, continuous navigation chrome. Unsupported capture falls back to neutral translucent material.

- Build 45: Vellum appearance, cached procedural paper grain, selective translucent frosted surfaces, light/dark palette and persisted solid-theme fallback. No real-time backdrop blur.

- Build 44: private assistant chat redesign, Markdown subset, copy replies and code, actual tool-stage indicator, retry incomplete requests without duplicating user messages, manual follow mode, unified message composer and confirmed new chat.

- Build 43: optically aligned top controls with press/rotation feedback; direct conversation language selection while paused or via pause-and-drain confirmation; unified settings language policy and stacked API fields, compact section spacing, actual version display.

- Build 42: full-width keyboard entry above centered playback controls, end session in options, symmetric rotation arrows, coordinated typography and more compact assistant composer.

- Build 41: coordinated tab ink and optical size transitions, compact press feedback without ripple or bounce, quick primary-page fades, and saved scroll state across navigation.

- Build 40: lighter 26sp page titles, four unified navigation glyphs, compact icon-label spacing and neutral conversation empty state.

- Independent standalone text/photo translation and bidirectional conversation, named 对话.
- Removed live AI suggestions, polishing and delegated conversation; private assistant, memory and historical search remain.
- Spotify-inspired compact conversation controls with real pause/resume of the same session and explicit end; simplified navigation and typography.
- Shared Wi-Fi connectivity glyph and face-to-face rotation icon.
- See [Assistant architecture and limitations](ASSISTANT.md).

## 0.6.29

- Negotiate TLS 1.2 or 1.3 for the desktop input profile, including Windows 10 Schannel. Certificate fingerprint validation and required ALPN remain unchanged. No unencrypted fallback.

## 0.6.28

- Distinguish TCP connection failures, TLS authentication failures and invalid receiver responses, including the attempted address.
- Initial pairing tries up to four advertised routes only when TCP connection fails before TLS. Explicit manual address selection remains authoritative. No replay after TLS starts or after a possible input dispatch.
- Android build and existing JVM tests pass. Windows runtime failure remains undiagnosed; no phone was attached to ADB.

## 0.6.27

- Pairing scanner: larger preview, preferred 1280x960 analysis resolution, tap AF/AE with auto-cancel, reused luminance buffers, full/center crop and alternate threshold/inversion QR decoding.
- Reuse recently authenticated routes for 120 seconds; stale routes receive a read-only probe before discovery. No automatic input retry. Keep text fields editable during connection and delivery work.
- Restore prior button radii and display specific macOS input failure reasons. Companion macOS 0.1.4. Actual scan speed, focus and target insertion require device verification.

## 0.6.26

- Refine Input layout and concise status text; remove decorative status indicators. Expand connection details only on request.
- Display authenticated receiver name, device model and local/target IP labels. Exchange optional bounded device names over the existing pinned TLS channel. Maintain backward compatibility with older receivers.
- Companion macOS and Windows 0.1.3 builds available. Device-level input and BLE are not verified.

## 0.6.25

- Move remote input into the main five-tab navigation as 输入 (Input), with a custom keyboard glyph and no temporary text-page button.
- Redesign the connection card and editable source/translation surface. Scan initiates authenticated pairing automatically, with retry and manual address options if necessary.
- Separate connection status from translation and delivery feedback. Explain why push is unavailable; no relaxation of mandatory pairing, certificate pinning or receiver authorization.
- Companion macOS UI updated to Interpreter Tools 0.1.2. Windows remains 0.1.1. Actual text insertion and BLE remain unverified.

## 0.6.24

- Remember authenticated remote-input peers in AES-GCM encrypted storage backed by Android Keystore.
- Discover the paired receiver via mDNS and retain manual private IPv4 address/port selection. TLS certificate pin validation is mandatory even after discovery.
- Check authenticated connection/authorization state and preserve unilateral local forget. No automatic resend after an ambiguous delivery result.
- Interpreter Tools 0.1.1 macOS and Windows x64 builds are available in the private AstroLink project. BLE remains unimplemented; actual Android/desktop interoperability is pending.
- 41 JVM tests pass (37 existing policy tests and four remote-input tests).

## 0.6.23

- Dedicated remote-input page: translate to Russian, edit the result, and explicitly push to Interpreter Tools on the local network.
- Mandatory initial QR pairing, TLS 1.3 certificate pinning, one-time bootstrap key, fresh in-memory session credential and unilateral local forget. No automatic retries or keyboard shortcuts. Remote input requires Android 10+; ordinary translation remains compatible with the existing minimum SDK.
- Desktop prototype in the private AstroLink repository. macOS loopback pairing and revocation verified; Android device camera, actual text insertion and Windows build remain unverified. No BLE support yet.

## 0.6.22

- Center the zoom dial independently of other controls. Move lens selection to the bottom-right circle, symmetric with the gallery thumbnail.
- Collapse and expand history by date; maintain the collapsed groups while navigating within the activity.
- Add optional on-device Sherpa-ONNX VITS speech packs and serialized AudioTrack playback. Russian MMS and Chinese/English MeloTTS are provisioned separately on a development device, with checked hashes. Retain system TTS when no local model is installed.
- Host inference produced samples using the Russian and Chinese models. Actual Android playback and latency still require a device test. Direct Chinese/Russian translation model replacement remains pending.

## 0.6.21

- Persist native and partner languages (default Chinese/Russian). Face-to-face mode rotates foreign-language text rather than always rotating translations; apply to partial captions and final text without changing archived content.
- Keep predominantly Russian sentences with embedded Latin acronyms intact and reuse unambiguous approved whole-phrase glossary matches in offline translation. ML Kit remains the translation backend; direct Chinese/Russian model quality is not yet improved or benchmarked.
- Add manual per-sentence playback, voice selection, media audio attributes, TTS error callbacks, and Chinese/Russian voice tests in settings. Local mode requires a locally available voice; the connected P30 Pro exposes only the iFlytek system TTS service. Actual voice playback requires device validation.

## 0.6.20

- Replace fixed light/dark tint rectangles with a locally sampled background, soft texture reconstruction and feathered alpha edges. Use the same rendering for live overlays and exported translated images.
- Replace discrete zoom buttons with an interactive curved logarithmic zoom dial, current magnification and a cobalt index. Retain pinch zoom, tap focus and the optional lens menu.
- Verify zoom clamping and feather falloff in JVM tests. Actual appearance and gesture response require device testing.

## 0.6.19

- Replace legacy tess-two/3.x recognition with Tesseract4Android 4.9.0 and pinned tessdata_fast 4.1.0 LSTM language data (zh/en/ru). Isolate the new on-device model directory.
- Use a native overlay ImageView in the camera preview container. Detect text independently of translation, map scaled OCR coordinates back to the preview, and track small translational movements between recognitions. Reject unmatched frames and invalidate on zoom/focus/lens changes.
- Run online refinement in parallel, reuse boxes on stable frames, and retry empty recognition. Save original first and publish local shutter results before visual API refinement; cloud refinement uses image pixels and OCR region IDs.
- Remove the persistent explanatory banner, keeping the network disclosure in the mode information and privacy settings.
- JVM tests validate motion tracking and scene rejection. Camera overlay rendering, OCR accuracy, frame timing and API outputs still need a connected Android device.

## 0.6.18

- Add device-aware zoom presets, pinch zoom, and rear-camera selection for cameras exposed through CameraX. Logical camera lens handoff remains controlled by the device.
- Tap to focus and meter with a transient cobalt focus bracket; indicate unsuccessful focus in amber. Invalidate translation overlays when changing zoom or lens.
- Validate zoom bounds in JVM tests. Physical lens access, touch focus and zoom responsiveness need device testing.

## 0.6.17

- Replace external camera with an in-app CameraX preview. Detect text-line regions locally, apply blurred background patches and translated text, invalidate stale patches after camera motion. Refine cached translations using the configured API without continuously uploading camera frames.
- Freeze the preview frame on shutter, save original immediately and add it automatically to an active conversation. Store a separate composited JPEG when overlay translation succeeds.
- Switch original/translated image in capture and history viewers; export the selected image to the gallery. Use a cobalt shutter ring and circular latest accessible gallery thumbnail, with permission fallback.
- Camera accuracy, responsiveness and microphone concurrency require device verification; captures currently use preview resolution.

## 0.6.16

- Keep original photos in app-private attachments, with thumbnail and zoom viewer; remove unreferenced photos on session deletion.
- Use DeepSeek Flash image input for online photo reading; fall back to local OCR. Preserve evidence notes, original text, translation and source time.
- Read offline photo attachments when generating a cloud summary; reuse successful visual readings and distinguish document terms from confirmed spoken outcomes.
- Disclose image transmission in network mode. Device camera/microphone concurrency and live vision API responses are not yet verified.

## 0.6.15

- Capture or select an image, run local OCR for Chinese, English and Russian, and translate with local or cloud services.
- Add reviewed photo text to a conversation or save it as a standalone record. Preserve source origin and OCR confidence in archives and AI summaries; do not retain photo originals in the archive.
- Include a reproducible fetch step for pinned OCR models. Camera, OCR quality and concurrent microphone behavior require device validation.

## 0.6.14

- Query account balance once at startup when cloud mode and network are available; defer the first check until connectivity returns if necessary. Share balance across screens and allow manual refresh.
- Show a small orange wallet warning for confirmed insufficient funds or available balance below CNY 5 / USD 1. Do not infer low funds from a failed request.
- Rename the settings section to API balance.

## 0.6.13

- Query DeepSeek account balance via the official read-only endpoint when opening settings or refreshing. Only use credentials configured for the official API host; respect local mode.
- Display available, topped-up and granted balances with currency and update time.
- Tighten ASTROLAB / Interpreter footer typography.

## 0.6.12

- Adopt inset grouped settings rows, consistent typography and section footers.
- Refine Chinese interface copy and retain project attribution.

## 0.6.11

- Reorganize settings and simplify copy; add the ASTROLAB copyright, developer credit and repository link.
- Show an orange offline indicator in network mode and nonmodal, debounced bottom notifications for disconnect/reconnect.

## 0.6.10

- Detect disconnected networks and avoid unnecessary cloud requests while preserving local transcripts.
- Derive pending AI summary status from persisted session contents, so offline sessions can be summarized after reconnecting or restarting the app.
- Interpret untranslated source text directly during AI summarization; require explicit action for historical records and respect local-only mode.

## 0.6.9

- Localize sound labels into Russian or English using nearby dialogue context; exclude labels from TTS and summary inputs.
- Generate detailed chronological session notes with confirmed outcomes, concrete fees and terms, follow-up actions, timestamps and uncertainties. Chunk long transcripts before synthesis.
- Render readable summary sections and support copying notes. Cloud API still required for generation.

## 0.6.8

- Add a compact translucent quick input bar to live interpretation. Submit typed text without interrupting the microphone.
- Preserve typed origin in session history with a distinct teal caption color, separate from correction highlighting.
- Allow text-only conversations to continue when recording starts, retaining pending translation jobs.

## 0.6.7

- Add a live interpretation header toggle to rotate translated captions 180 degrees without altering source text or archives.
- Increase ordinary VAD silence endpoint to 550 ms and maximum speech duration to 8 s; experimental mixed mode retains its previous settings.
- Reject severely incomplete Chinese alternative hypotheses and retain Chinese script in Russian mixed transcripts.

## 0.6.6

- Prefer SenseVoice for Chinese speech and add a Chinese-priority mode.
- Keep experimental language segmentation out of automatic recognition.
- Reject repetitive punctuation and symbol-only recognition or translation results; mark failed segments.
- Twenty JVM tests passed. Chinese routing was compared on three synthetic speech samples on macOS; device accuracy remains unverified.

## 0.6.5

- Improve acoustic language boundaries and probe English-dominant segments independently.
- Experimental CED Tiny sound event captions; classification may be skipped while speech recognition is busy.
- Emphasize session date and weekday; show full date and time in session details.
- Eighteen JVM tests passed. Mixed speech and sound event accuracy still require device testing.

## 0.6.4

- Normalize uppercase English emitted by SenseVoice, retaining common technical acronyms and matching Whisper casing when available.
- Mixed-language recognition remains experimental.

## 0.6.3

- Swipe left on a session to reveal Delete; tap again to confirm. Swiping never deletes directly.

## 0.6.2

- Add acoustic language probing and segmented transcription for Chinese, English and Russian code-switching.
- Keep recognized source text unchanged by cloud translation.
- Fifteen JVM regression tests passed.

## 0.6.1

- Show capture timestamps on each caption pair in live and saved sessions.

## 0.6.0

- Optional Russian streaming preview using T-one CTC; final recognition remains Whisper.
- Tap a word in a completed caption to edit its sentence. Re-translate edited source text and retain manual revisions in session history.
- Highlight inserted or replaced tokens; reject stale translation results.
- Thirteen JVM regression tests passed.

## 0.5.2

- Restore Whisper and VAD parameters from 0.4.1.
- Reject repetitive or implausible provisional hypotheses; retry abnormal final recognition and retain unresolved source text in the session.
- Preserve Russian technical phrases with Latin abbreviations and process Russian cloud translations in transcript order.
- Distinguish provisional local translation from cloud output.
- Eleven JVM regression tests passed.

## 0.5.1

- Refine navigation glyphs, translation editor and result actions.
- Compact capture controls and render a rolling history of microphone levels.
- Refine bilingual typography and group sessions by date.
- Debug build and eight JVM tests passed.

## 0.5.0

- SenseVoice INT8 assists Chinese–English code-switching. Russian remains on Whisper Base.
- Reduce Whisper tail padding and VAD endpoint delay; preheat ASR on opening the live page.
- Up to three concurrent live translation requests; captions update in place and TTS follows transcript order.
- Animate new provisional text, translated captions and the input meter.
- Local / online mode selector on translation and interpretation pages. Local mode disables DeepSeek requests and uses offline system voices.
- Debug build and eight JVM tests passed. Synthetic mixed-language audio reproduced the Whisper translation issue and SenseVoice retained both scripts. Android latency and mixed-speech accuracy await device testing.

## 0.4.1 — 2026-11-25

- API failures no longer trigger a fresh request for every queued segment: transient failures use a 15-second cooldown, HTTP 429 defaults to 30 seconds and respects numeric Retry-After (bounded to 1–300 seconds); authentication/configuration errors wait for settings save or configuration change.
- Only approved terms matching the current text or three preceding segments enter the cloud glossary prompt, at most 24 entries.
- Audio level updates limited to roughly 12.5 Hz; recognition overload and decoding warnings remain visible separately from normal recording status.
- Ignore typed translation results if text or target changed while the request was in flight.
- Four JVM tests cover the 60-second grouping boundary, confirmed and relevant term selection, credential changes and API retry intervals.
- Debug build and four JVM tests passed.

## 0.4.0

- Continuous chronological transcript, provisional gray text, paired local/cloud translations, fixed controls, scroll following and one-minute grouping based on audio timestamps.
- Whisper repeated decoding is opportunistic: preview work runs when the ASR queue is idle. Final VAD segments are decoded independently; previews may be skipped on slower hardware.
- Offline and cloud live translation run on independent serial workers.
- Grouped glossary with language/category filtering, searchable examples and confirmation workflow.
- Initial deployment on Huawei P30 Pro.

## 0.3.0

- Replaced demo homepage with functional tabs; removed repeated titles and debug captions.
- Upgraded to sherpa-onnx 2.0.3 and multilingual Whisper Base INT8 with zh/en/ru language candidates.
- Fixed target selector to display the resolved target language rather than the internal Auto mode.
- Installed on Huawei P30 Pro and launched.

## 0.2.0 / 0.1.0

- Initial Compose UI, microphone capture, encrypted credentials, local recognition, ML Kit, DeepSeek enhancement, session summaries, glossary, TTS and foreground microphone service.
