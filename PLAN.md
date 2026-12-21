# LLMChat — Plan

An Android chat client (text, images, voice) for the llama.cpp server hosted locally
on this machine. Distributed via GitHub Actions → GitHub Releases → Obtainium
(same pipeline pattern as `noted`), Google Play later.

## Verified server facts (192.168.8.184:8080, llama.cpp `llama server`)

- OpenAI-compatible API: `GET /v1/models`, `POST /v1/chat/completions`.
- Model: `unsloth/Qwen3.8-27B-GGUF:UD-IQ3_XXS` (text-only, no vision).
- **Streaming works**: SSE `data:` chunks; deltas carry `content` and a separate
  `reasoning_content` (the model thinks before answering — the client should not
  show thinking tokens inline; see UI below).
- **Images not supported by this model**: sending `image_url` content returns
  HTTP 500 `image input is not supported - hint: ... provide the mmproj`.
  → Image support is built in the client now (first-class message model), and
  when a vision model is hosted (e.g. Qwen2.5-VL + mmproj) it works with zero
  client changes. Until then, the client surfaces the server error gracefully.
- No auth configured; server bound to 0.0.0.0 (LAN).

## Stack (pinned as of T1, 2026-12-21)

| Concern | Choice | Notes |
|---|---|---|
| Language | Kotlin 2.4 (KGP 2.4.21) | Ecosystem (Compose BOM 2026.12.00, coroutines 1.11, serialization 1.13) is compiled with Kotlin 2.4; Hilt 2.61 caps at metadata 2.4.0, so KGP 2.5.x is not usable yet |
| UI | **Jetpack Compose** (Material 3) | Deliberate deviation from `noted` (ViewBinding): streaming chat UI (incremental tokens, image bubbles, mic/composer) is far cleaner in Compose, and it's the current standard |
| min/target/compile SDK | 26 / 35 / 37.2 | min 26 matches `noted`; current AndroidX requires compileSdk ≥ 37.2 (AGP 9.5 max API 37) |
| Gradle | AGP 9.5.3, Gradle 9.9.4 wrapper | AGP 9 has **built-in Kotlin** (no `org.jetbrains.kotlin.android` plugin); KGP 2.4.21 pinned via root `buildscript` classpath; CI uses Temurin 17 |
| Arch | MVVM + clean layering, Hilt DI | `domain` / `data` / `ui` packages, constructor-injected repos, Hilt for wiring |
| Network | OkHttp + hand-rolled SSE reader | No Retrofit: one endpoint; keeps SSE parsing testable in isolation |
| DB | Room | conversation list + message history |
| Config | EncryptedSharedPreferences (`security-crypto`, same as `noted`) | server URL, model, optional API key |
| Voice | `SpeechRecognizer` (platform API) behind a `Transcriber` interface | On-device when available; interface keeps it swappable (e.g. Waveform) and testable |
| Lint | ktlint (format) + Android Lint | `noted` uses ktlint; we add Android Lint as the quality pass |
| Tests | JUnit4 + MockWebServer + coroutines-test (JVM); Room testing + Compose UI tests (instrumented) | Unit tests must be emulator-free so CI is fast and reliable (same as `noted`) |

## Architecture

```
app/
  domain/            ChatSession, ChatMessage, ContentPart (Text | Image)
                     ChatRepository (interface), Transcriber (interface)
  data/
    remote/          ChatApi (interface) / OkHttpChatApi — SSE streaming client
                     dto/ — request/response models (Gson-free: kotlinx.serialization or Moshi)
    local/           ChatDatabase (Room), ChatDao, MessageEntity, mappers
                     ChatRepositoryImpl — combines remote + local
                     SettingsStore — server URL / model / key
  ui/
    chat/            ChatScreen (Compose): message list, streaming bubble,
                     composer (text field, 📷 attach, 🎤 mic, send/stop)
    conversations/   ConversationListScreen
    settings/        SettingsScreen (+ "test connection" against /v1/models)
    viewmodel/       ChatViewModel, ConversationsViewModel, SettingsViewModel
  voice/             SpeechTranscriber (impl of domain.Transcriber)
  LlmChatApp, DI modules (Hilt)
```

Rules (enforced by code review, tested via construction):
- UI never touches `data/`; ViewModels inject interfaces only.
- `OkHttpChatApi` and SSE parser are pure JVM classes → testable without Android.
- Streaming = `Flow<ChatEvent>` (`Token(text)`, `Thinking(text)`, `Done`, `Error(msg)`).

### Message model

`ChatMessage { role, parts: List<ContentPart>, reasoning, createdAt }`,
`ContentPart = Text(String) | Image(dataUrl, mimeType, width, height)`.
This is exactly the OpenAI wire shape, so the client is a general
OpenAI-compatible chat client — vision works the day a vision model is hosted.

### Streaming UX

- Assistant bubble grows token-by-token from `content` deltas.
- `reasoning_content` deltas go to a collapsed "Thinking…" expander (the 27B
  model thinks for a while; users need to see *something* while waiting).
- **Stop** button cancels the in-flight request (OkHttp call cancellation).

### Images

- Attach via PhotoPicker (no permission prompt), downscale to ≤1600px,
  JPEG q80 → base64 `data:` URL.
- Rendered in bubbles (both sent and received).
- Against the current text-only server: request fails with 500 → show a
  clear snackbar "Server model doesn't support images" and keep the message
  locally marked as failed.

### Voice

- Mic in composer → `SpeechRecognizer` listens → partial results fill the
  text field → user edits/sends. Works offline where the platform supports it.
- `Transcriber` interface: `start(onPartial: (String) -> Unit, onResult: (String) -> Unit)`,
  `stop()`, `cancel()`.

### Settings / connectivity

- Server URL (default prefilled from `BuildConfig`), model name
  (default `unsloth/Qwen3.8-27B-GGUF:UD-IQ3_XXS`), optional API key.
- **Test connection** → `GET /v1/models`, show first model found.
- `networkSecurityConfig` allows cleartext (LAN HTTP to a local server).

## Tests

| Layer | Tests | Type |
|---|---|---|
| SSE parser | chunks → events, split chunks, `[DONE]`, mid-token errors | JVM unit |
| API client | streaming happy path, 500/4xx mapping, timeout, cancellation | JVM unit, MockWebServer |
| DTOs | (de)serialization incl. `ContentPart` image URL | JVM unit |
| Repository | fake API + fake DB → history, error mapping | JVM unit |
| ViewModels | streaming state, stop, send-with-image, retry | JVM unit, coroutines-test |
| Mappers | domain ↔ Room | JVM unit |
| Room DAO | CRUD on in-memory DB | instrumented |
| UI smoke | app launches, renders conversations screen | instrumented (Compose test) |

## CI/CD (`.github/workflows/release.yml`, mirrors `noted`)

- **Job 1 `check`**: `ktlintCheck` → `lint` → `test` (JVM unit tests only).
- **Job 2 `release`** (needs check): `assembleRelease` with
  `BUILD_NUMBER=${{ github.run_number }}` → `apksigner` sign with secrets →
  `softprops/action-gh-release` → GitHub Release `v{run_number}`.
- `versionCode = BUILD_NUMBER`, `versionName = "1.{BUILD_NUMBER}"` (same as `noted`).
- **Obtanium**: user adds the repo as a GitHub Releases source → done.

### Repo secrets (set once, in GitHub web UI)

| Secret | Value |
|---|---|
| `SIGNING_KEY` | `base64 -w0 llmchat.jks` |
| `KEY_ALIAS` | `llmchat` |
| `KEY_STORE_PASSWORD` | … |
| `KEY_PASSWORD` | … |

Keystore is generated locally (`keytool`, RSA 2048, 10000 days) and **only**
lives in secrets — never committed (same as `noted`).

## Out of scope / stretch (after MVP)

Markdown rendering w/ code blocks, regenerate last answer, conversation
search/delete, theme picker, CI emulator job for instrumented tests,
Google Play (AAB + Play signing — separate track later).

## Risks / notes

- Phone must be on the same LAN (Wi-Fi) as 192.168.8.184; server has no TLS.
  Acceptable for LAN-only; Play later may want a public endpoint — not now.
- 27B model: first-token latency + thinking time is significant; Stop button
  and the thinking indicator are therefore part of MVP UX, not polish.
- `SpeechRecognizer` needs Google Play Services; on a Play-less ROM the mic
  button shows an error snackbar.
