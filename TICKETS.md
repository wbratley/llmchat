# LLMChat — Tickets

Order is build order; each ticket lands as its own commit(s) on `main`
(CI runs on every push from T2 onward). See `PLAN.md` for architecture.

## T1 — Project scaffold

- [x] `git init` (main), `.gitignore`, `.editorconfig` (copy `noted` conventions)
- [x] Gradle wrapper, `settings.gradle.kts`, root `build.gradle.kts`,
      `app/build.gradle.kts`: AGP 8.x latest stable, Kotlin 2.x,
      Compose BOM, Room, OkHttp, Hilt, DataStore-free (EncryptedSharedPreferences),
      ktlint plugin (android style, like `noted`)
- [x] minSdk 26, targetSdk/compileSdk 35, namespace `com.wbratley.llmchat`
      (or chosen id), `versionCode` from `BUILD_NUMBER` env like `noted`
- [x] Hilt `LlmChatApp`, empty Compose `MainActivity` ("LLMChat" placeholder)
- [x] `local.properties` / `ANDROID_HOME=/home/ice52/android-sdk` build works locally

**DoD:** `./gradlew assembleDebug` produces an installable APK; `ktlintCheck`
passes on the empty skeleton.

## T2 — CI pipeline + repo + signing secrets

- [x] GitHub repo `wbratley/llmchat`, push
- [x] `.github/workflows/release.yml` — two jobs, mirroring `noted`:
      `check` (ktlintCheck → lint → test), `release`
      (assembleRelease → apksigner with secrets → action-gh-release, tag `v{run_number}`)
- [x] Generate `llmchat.jks` (keytool, RSA 2048, 10000d, alias `llmchat`),
      set the four secrets (`SIGNING_KEY`, `KEY_ALIAS`, `KEY_STORE_PASSWORD`,
      `KEY_PASSWORD`) in repo settings
- [x] `gradle.properties`, workflow needs Temurin 17 + Android SDK (preinstalled on runner)

**DoD:** push to `main` → green `check`, and a GitHub Release with a signed
APK appears (verify signature with `apksigner verify`).

## T3 — Domain model + Room persistence

- [x] `domain`: `ChatSession`, `ChatMessage`, `ContentPart` (Text|Image),
      `ChatRepository` interface, `MessageRole`
- [x] `data/local`: Room `ChatDatabase`, entities/DAOs for sessions+messages,
      mappers (domain ↔ entity)
- [x] `ChatRepositoryImpl`: load/save sessions & messages,
      auto-title conversation from first user message (first 40 chars)

**DoD:** mappers + repo tests (fake DB in JVM where possible,
in-memory DB instrumented test for DAO) pass.

## T4 — OpenAI-compatible streaming API client

- [x] `data/remote`: request/response DTOs (messages incl. `ContentPart`,
      completion chunks) — kotlinx.serialization
- [x] Pure JVM **SSE parser** (string stream → events; handles split chunks,
      `data: [DONE]`, keep-alive comments, trailing errors)
- [x] `ChatApi` interface + OkHttp impl: `stream(messages) : Flow<ChatEvent>`
      (`Token`, `Thinking(reasoning_content)`, `Done`, `Error(code, message)`);
      cancellation-safe; connect/read timeouts
- [x] No Android deps in this package

**DoD:** MockWebServer tests: happy-path stream with interleaved
`reasoning_content`, mid-stream 500, HTTP 4xx error mapping, client
cancellation, `[DONE]` handling. (Also verified against the live server at
127.0.0.1:8080 during dev.)

## T5 — Settings (server URL / model / key, connection test)

- [x] `SettingsStore` (EncryptedSharedPreferences): `serverUrl`, `model`,
      optional `apiKey`; defaults prefilled via `BuildConfig`
      (url `http://192.168.8.184:8080`, model `unsloth/Qwen3.8-27B-GGUF:UD-IQ3_XXS`)
- [x] `SettingsScreen` (Compose): fields + **Test connection**
      (`GET /v1/models` → show model list / error)
- [x] Network security config allowing cleartext (LAN)
      Cleartext-to-any-host is a deliberate decision (see the comment in
      `network_security_config.xml`): the servers are user-configured LAN
      endpoints chosen at runtime, so per-domain rules cannot enumerate them;
      tightening stays open until a fixed public endpoint exists.

**DoD:** settings persist across app restart; Test connection against
192.168.8.184:8080 shows the model; unit test for store defaults/parsing.

## T6 — Chat UI (MVP conversation experience)

- [x] `ConversationsScreen`: list, new-chat FAB, (delete later/stretch)
- [x] `ChatScreen`: message list (user/assistant bubbles, image parts
      rendered), streaming assistant bubble, "Thinking…" expander fed by
      `reasoning_content`, **Stop** button while generating
- [x] Composer: auto-size text field, send (Enter), attach button, mic button
      (placeholder until T8), failed-message state + retry
- [x] `ChatViewModel`: owns stream state (Idle/Streaming/Done/Error),
      persists via `ChatRepository`, handles cancel

**DoD:** manual E2E against 192.168.8.184:8080 — send text, watch tokens
stream, Stop works, history survives app kill (pending: on-device via
Obtainium install); ViewModel unit tests
(fake repo, coroutines-test) for streaming states, stop, retry.

Notes: attach/mic composer buttons land with T7/T8 (no core-set icon for
them yet). Repo `retry()` re-streams against existing history after removing
the failed placeholder; final persistence (incl. Stop's partial answer) runs
on a write scope that survives collector cancellation.

## T7 — Image input

- [ ] PhotoPicker (no permission), downscale ≤1600px + JPEG q80 ( Coil or
      plain Bitmap processing — decide, prefer no extra dep),
      `ContentPart.Image` in composer
- [ ] Wire through `ChatRepository` → API client (data-URL)
- [ ] Graceful failure vs text-only model: snackbar
      "Server model doesn't support images (HTTP 500)", message marked failed
- [ ] Image rendering in bubbles (sent + any received)

**DoD:** unit test: image attachment produces correct `image_url` data URL in
request body (MockWebServer capture); manual: send image to 8080 → clean
error banner, no crash; image thumbnails render in list.

## T8 — Voice input

- [ ] `domain.Transcriber` interface; `voice/SpeechTranscriber`
      (SpeechRecognizer impl: partials → text field, final → field,
      errors surfaced)
- [ ] Mic button UX in composer (idle → listening → done), error snackbar
      when recognizer unavailable
- [ ] Hilt wiring; `TRANSCRIBER` not needed in AndroidManifest (API-based)

**DoD:** manual on phone: mic → speak → text appears → send → server replies;
unit test for a `FakeTranscriber` driving the ViewModel (listening state,
cancellation).

## T9 — Instrumented tests + polish

- [ ] Room DAO instrumented tests (in-memory), Compose UI smoke test
      (launch → conversations screen renders)
- [ ] Polish: empty states, error/retry copy, dark Material 3 theme
      (lean dark, `noted`-ish), loading shimmer while connecting
- [ ] README.md: features, build/test/run instructions, CI/secrets table
      (copy `noted` README structure), Obtanium setup note

**DoD:** `./gradlew test connectedCheck` passes on a connected device/emulator;
README accurate.

## T10 — Obtainium distribution check + Google Play prep notes

- [ ] Verify a fresh Obtainium install from the GitHub Release works
      (add repo as GitHub source on a device)
- [ ] README section: Obtanium setup; Play-console track for later
      (AAB, Play App Signing — deliberately deferred)

**DoD:** app installable via Obtainium on the phone; README documents it.

## T11 — Controlled web search (per-session, logged, no flood gates)

The model may do web searches, but only through a controlled channel the
user explicitly enables per conversation. Architecture: the app talks only
to the LAN SearXNG box (`/search?format=json`); the model's only network
effect is a query string. Search is OFF by default and OFF unless the user
toggles it on in the conversation (confirm dialog).

- [x] `domain.SearchSettings` (endpoint, maxResults, allow/block domains) in
      EncryptedSettingsStore; settings screen fields
- [x] `domain.SearchBlockDetector`: pure streaming state machine that splits
      model output into visible text + fenced ```search JSON calls;
      malformed/unclosed fence → failed message
- [x] `domain.WebSearcher` interface + `data.remote.SearxngWebSearcher`
      (OkHttp GET, JSON results, size/time caps)
- [x] `domain.SearchPolicy`: domain allow/block filtering (suffix match);
      results stripped of disallowed domains BEFORE reaching the model
- [x] `search_events` Room table (session, message, ts, query, status,
      results) + DAO; events attached to `ChatMessage`, rendered as
      expandable chips (query + result domains) under the assistant bubble
- [x] Repository streaming loop: on search call → cancel current stream,
      run search (persist event), re-invoke model with results as a
      user-role message; caps: 3 searches/turn; follow-up transcript
      accumulates so multi-search turns work
- [x] Per-session toggle: `sessions.searchEnabled` (default false),
      TopAppBar toggle in chat with confirm dialog; `ChatEvent.SearchStarted`
      surfaced in the streaming bubble
- [x] Tests: detector (split across chunks, malformed, nested), policy,
      SearxngWebSearcher (MockWebServer), repository search loop (fake
      searcher: happy, failure, cap, malformed), viewmodel toggle
      (incl. per-session gate: search settings passed only when the
      session toggle is on)

**DoD:** with search ON, a question requiring the web produces an answer
citing a URL; `search_events` row + UI chip visible; with search OFF the
same question gets no search; stop mid-search keeps the partial answer;
no code path in the app can reach any host other than the configured
llama + searxng endpoints.

**Ops:** SearXNG at /home/ice52/searxng (venv, run.sh/stop.sh, log in
searxng.log); provider = bing (DDG/mojeek IP-blocked, startpage CAPTCHA —
see README-llmchat.md).

**On-device bugs found & fixed during E2E (2026-12-27):**

1. `callbackFlow` block returned while the channel was still open (persistence
   ran on an async write scope that closed it later) → kotlinx.coroutines
   throws `IllegalStateException('awaitClose …')` after every normal turn,
   silently swallowed by the ViewModel. Fixed: `close()` is called at the
   end of the block (finally), before it returns. Regression test runs the
   flow with a real async write dispatcher.
2. `OkHttpChatApi` did socket I/O (`response.close()`, error-body read) on
   the collector's thread (main) → `NetworkOnMainThreadException` right
   after the model's fence, killing the search loop (looked like "model
   didn't search"). Fixed: all socket I/O in `withContext(Dispatchers.IO)`;
   on cancellation `invokeOnClose { call.cancel() }` releases the call.
3. Per-session permit was UI/persistence only: `ChatViewModel.search()`
   now returns null unless the session toggle is on, so the repository never
   injects the search protocol for a search-off conversation.

## T12 — Spectrum news feeds (per-session, logged, egress-constrained)

A second web tool next to search: live UK news across the political spectrum,
backed by the LAN `newsbox` service (`GET /news?limit=&topic=`, clustered
headlines from ~10 outlets; source of truth for feeds/clustering is the local
`newshash` project). Same rules as T11: off by default, per-session toggle,
every call logged, model influences only topic/limit — never the host.

- [x] `domain.NewsFetcher` / `NewsModels` (outlet, lean, cluster)
- [x] `data.remote.NewsBoxClient` (OkHttp, JSON, size caps via limit 1-10)
- [x] `ToolKind { SEARCH, NEWS }`; `SearchEvent.kind`; `search_events.kind`
      column (schema v3, auto-migration)
- [x] `WebToolDetector` (was `SearchBlockDetector`) parses ```search and
      ```news; empty topic = "today's top stories"
- [x] `SearchSettings.newsEndpoint` + settings field ("empty = news off")
- [x] Repository: news branch in the tool loop, results rendered to the model
      as "Outlet [lean]: title — url" clusters
- [x] UI: news chip under the reply (`ic_news`), in-flight "Fetching news…"
- [x] Tests: detector (news fence, empty topic, limit clamp), repository
      (news happy path, missing endpoint, fetcher failure), settings store

**DoD:** with web tools ON, "top stories across the spectrum" → a NEWS row in
`search_events`, a chip under the reply, and an answer citing outlets; with
tools OFF nothing is fetched. No code path reaches any host other than the
configured llama / searxng / newsbox endpoints.

**Status 2026-12-29:** done. 140 JVM tests green; on-device E2E verified
(session 3 on the emulator: NEWS row in `search_events`, chip + spectrum-framed
answer in the bubble). The blocker — the model emitting its native XML
tool-call format — and six related defects were fixed in the four commits
after `1d20c05` (GitHub issues #1–#7). Remaining hardening is tracked in the
issue tracker (#8–#20).

### GitHub issues (quality pass 2026-12-28)

Bugs and hardening items live in the GitHub issue tracker
(https://github.com/wbratley/llmchat/issues), prefixed by priority
(`[P0]`…`[P3]`). #1–#7 were fixed directly; the rest are delegated.

---

### Dependencies

```
T1 → T2 → T3 ─┐
              ├→ T5 → T6 → T7 ─┐
              └→ T4 ───────────┘        ├→ T9 → T10
                                        ├→ T8
                                        └→ T11 → T12 (after T6)
```
(T3/T4 parallelizable; T7/T8/T11 parallelizable after T6.)
