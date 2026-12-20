# Stardive v1.2.0

A plain-Java Android screen-control agent with a compact status-bar pill and a
Termux "brain bridge" — **no Wi-Fi, no ADB, no Wireless Debugging and no root
required**. Everything between the bridge and the phone runs over the device's
own loopback interface (`127.0.0.1`). Android package/applicationId remains
`com.freefall.mobile`.

Stardive v1.2.0 keeps all v1.1.0 features and adds instant Gemini Live
audio-to-audio voice, 0ms pre-cached live screen vision, GUI-grounding model
presets with normalized 0-1000 coordinate fallback, a WindMouse human gesture
engine, and a one-tap Stardive Quick Settings tile.

---

## What is new in v1.2.0

- **Mode A — No-popup Gemini Live audio-to-audio voice** — `LiveAudioSocketClient.java`
  opens a persistent plain-Java TLS WebSocket to `BidiGenerateContent`, streams
  raw 16kHz PCM microphone audio via `AudioRecord`, plays 24kHz PCM chunks via
  `AudioTrack`, and supports instant barge-in (RMS threshold flushes playback).
  Silent Accessibility screenshots (~540p, ~30KB JPEG) are streamed over the
  same socket at most once per 1.2s only when the screen hash changes. Live
  function calling is wired for `tap_id`, `human_tap`, `human_swipe`,
  `type_text`, `scroll` and `open_adfree_browser`. Strictly **no MediaProjection
  and no InkOverlay**.
- **Mode B — Fast streaming BYOK voice** — `FastVadStreamingVoice.java` adds a
  ~400ms silence end-of-speech VAD (350–450ms range), SSE token streaming
  (`ProviderEngine.streamOpenAi`) and a **First-Clause TTS** splitter that
  starts speaking as soon as the first 4–6 words (default 5) or punctuation
  (`. ! ? ,`) arrives while the rest of the response keeps streaming.
- **0ms pre-cached live screen vision** — `LiveScreenCache.java` updates the
  live Accessibility node tree + bounds on every `TYPE_WINDOW_STATE_CHANGED` /
  `TYPE_WINDOW_CONTENT_CHANGED`, and silently pre-captures the latest 540p JPEG
  (~30KB) in RAM via `AccessibilityService.takeScreenshot()`, throttled to
  >=1100ms and skipped when the UI signature hash is unchanged. Capture wait at
  speech-end is 0ms.
- **GUI-grounding presets + 0-1000 coordinate fallback** — Section 5 adds
  1-tap presets for **GUI-Owl-1.5**, **UI-TARS-1.5** and **Open-AutoGLM
  (`autoglm-phone`)**. `GuiCoordinateParser.java` maps normalized 0–1000
  coordinates to screen pixels when no Accessibility `tap_id` exists, followed
  by a 400ms Check-Then-Act verification and up to 2x `zoom_region` retry.
- **Human gesture engine** — `HumanGestureEngine.java` implements plain-Java
  WindMouse physics (gravity 9, wind 3, max step 15, damped distance 12) and
  cubic Bezier smoothing rendered as multi-point `GestureDescription`
  `Path`s. Three switchable modes (Section 5 or voice):
  `STRAIGHT` (~90ms direct), `HUMAN_CURVE` (default; WindMouse + cubic Bezier,
  ease-in/out, randomized 55–115ms tap duration, subtle ±4dp Gaussian jitter
  strictly clamped inside the target safe bounding box) and `ORBIT_ARC`
  (circular/curved loop drags via `Path.arcTo` multi-segment arcs for curved
  swipes, radial/joystick motion). Voice toggles: `straight mode`,
  `human curve`, `orbit arc`, `live mode on/off`.
- **Stardive Quick Settings tile** — `StardiveTileService` toggles Stardive in
  one tap over any app (the legacy `SkyPilotTileService` remains only as a
  deprecated subclass alias). The exact 132dp × 32dp `#000000` status-bar pill
  remains the only floating UI: zero old floating circular orbs, zero
  MediaProjection, zero InkOverlay.
- **Tests** — `tests/test_v120_features.py` covers WindMouse curved paths +
  safe-box jitter clamping, the First-Clause TTS stream splitter, the 0–1000 GUI
  coordinate parser and a zero MediaProjection/InkOverlay/floating-orb regression
  guard.

---

## What was new in v1.1.0

- **Full Stardive rebrand** — app label, accessibility service, notifications,
  widget, Study Notes path (`/sdcard/Download/Stardive_Notes.md`) and release
  assets (`stardive-v1.1.0-*.apk`). Package ID stays `com.freefall.mobile`.
- **Exact status-bar pill** — `StatusBarIslandOverlay.java` draws a flat
  `#000000` capsule, 132dp × 32dp, radius 16dp, at top-center `y=4dp`
  (`FLAG_NOT_FOCUSABLE | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS`,
  display-cutout mode `ALWAYS` on API 30+). Left padding 11.75dp, right padding
  10.5dp, left `VoiceWaveIconView` 16.875dp × 15.95dp (`translationY -0.45dp`)
  and right `Stardive` label (white, 12.5sp sans-serif-medium/600, single line,
  no font padding).
- **Three-path voice wave icon** — `VoiceWaveIconView.java` uses the exact
  face + inner wave + outer wave paths, white 14f stroke with round caps/joins,
  scale `(w/270, h/255)`, translate `(-340, -200)`, and staggered Path 2/3
  alpha pulse 0.35→1.0 modulated by mic RMS while listening/speaking.
- **Spring-morph pill controls** — tap morphs 132×32 → 280×60 (radius 30dp)
  with voice icon + short status (`Listening...` / `Working...`) left and two
  circular buttons right: `#23252B` Mic Mute toggle and `#FF3B30` Stop (`×`).
  Tap outside or Stop collapses smoothly.
- **Old orb removed** — no `JellyOrbView`, orb RMS glow, drag/dock logic,
  edge-tab orb or floating circular orb remains. Only the Stardive pill exists.
- **Android 16 touch-freeze safety** — every full-screen `MATCH_PARENT`
  `WindowManager.LayoutParams` overlay (`NumberOverlay`, `PointerOverlay`) is
  non-touchable (`FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE |
  FLAG_LAYOUT_IN_SCREEN`). Hardware emergency kill switch: press
  **Volume Down 3× within 1500ms** in `AccessibilityService.onKeyEvent` to
  remove all overlays and stop all active tasks. The persistent notification
  also has a **STOP ALL OVERLAYS** action.
- **Gemini Live video removed** — deleted `GeminiLiveEngine`,
  `LiveWebSocketClient`, `ScreenStreamCapturer`, `InkOverlay` and
  `FOREGROUND_SERVICE_MEDIA_PROJECTION`. Silent Accessibility screen reading,
  voice/TTS Aoede and quiet `ChatStore` remain.
- **BYOK Provider Engine** — `ProviderEngine.java` uses pure-Java
  `HttpURLConnection` for Gemini REST (`generateContent`) and any
  OpenAI-compatible Chat Completions endpoint. Section 5 presets: **Gemini
  REST**, **OpenRouter**, **DeepSeek**, **OpenAI**, **Claude (OpenRouter)** and
  **Local Server** (`http://127.0.0.1:8080/v1`). Enter Base URL + Model ID +
  API Key; keys are encrypted via Android Keystore AES/GCM/NoPadding and are
  never logged or hardcoded.
- **Ad-Free AI Browser** — `AdFreeAiBrowserActivity.java` is a plain WebView
  with Brave-style two-layer blocking:
  1. `shouldInterceptRequest()` blocks ad/tracker/video-ad domains and
     patterns (`doubleclick`, `googlesyndication`, `googleadservices`,
     `adservice`, `taboola`, `outbrain`, `pubmatic`, `rubiconproject`, `openx`,
     `criteo`, `appnexus`, `adsrvr`, `adnxs`, `unityads`, `applovin`, `vungle`,
     `inmobi`, `ironsrc`, `chartboost`, `moatads`, `scorecardresearch`,
     `amazon-adsystem`, `facebook.net/tr`, `/pagead/`, `/ads/`, `vast`, `vmap`,
     `ima3.js`, …) and returns an empty `200 text/plain` response.
  2. `onPageFinished()` injects CSS + a `MutationObserver` hiding ad
     containers, sticky banners, video pre-roll overlays and popup backdrops.
  - Toolbar has a **blocked-ads counter pill**.
  - AI web-control JS bridge and agent tools: `open_adfree_browser(url)`,
    `extract_web_elements()` (compact numbered interactive DOM elements),
    `click_web_id(id)` and `type_web_id(id, text)`.
- **Tests** — `tests/test_guards.py` covers removed MediaProjection/InkOverlay
  refs, MATCH_PARENT overlay touchability, ad-blocker URL matcher unit tests,
  BYOK provider config/URL builders, exact pill/icon specs, kill switch,
  rebrand/version and XML validation.

### Retained v1.0.0 features

Set-of-Mark AI Vision (`[1]`/`[2]`/`[3]` badges + `tap_id`), Check-Then-Act
post-tap verification (~400ms, `[TAP_HAD_NO_EFFECT]`), Clean Search Query
Extractor, 30-step autonomous `AgentRunner` with `update_plan` checklist and
one-line screen digests, `zoom_region` 2x crop, `open_deep_link`,
`hand_to_user` banking/OTP/password handoff, SafetyGate risky-action
confirmation + 3-second cancellable Send/Post/Delete countdown, 2-Word Early
Start, Pro Voice Typing, custom Voice Macros, Study Mode notes
(`/sdcard/Download/Stardive_Notes.md`), encrypted key vault with optional PIN
lock, Chat History, Local `/mcp` toggle + Copy MCP Config, 2×1 home widget,
Quick Settings tile, pointer overlay, numbered badge overlay, and Battery ->
Unrestricted shortcut.

---

## Quick start

### 1. Install the APK

Download `stardive-v1.2.0-signed-release.apk` (when release keystore secrets
are configured) or the fallback `stardive-v1.2.0-debug.apk` from the
repository's **Releases** page (or the **Actions** run artifacts). Open it on
the phone and allow "Install unknown apps" for your browser/file manager.

### 2. Grant permissions inside the app

Open **Stardive** and use the buttons on the setup screen:

1. **Overlay permission** — *Display over other apps*.
2. **Microphone + notifications** — runtime permission dialog.
3. **Accessibility** — Settings -> Accessibility -> Installed apps ->
   **Stardive Screen Agent** -> On. This starts the loopback agent on
   `127.0.0.1:8765`.
4. **Start floating status pill** — the 132dp × 32dp `#000000` pill appears at
   the top center. Tap **Preview Pill States (cycle all 7)** to preview all
   states without an API key.

Tap **Check local agent**; it should report `Agent online on 127.0.0.1:8765`.

### 3. Use it

- Tap the status pill once to expand and start the always-on hybrid mic. The
  pill morphs to 280dp × 60dp with **Mic Mute** and **Stop** buttons; tap
  outside the pill or **Stop** to collapse and stop. The notification also has
  **STOP MIC** and **STOP ALL OVERLAYS** actions.
- Hardware kill switch: press **Volume Down 3 times within 1.5 seconds** to
  immediately remove all overlays and abort active tasks.
- Speak instant commands: `screenshot`, `scroll down`, `scroll up`, `back`,
  `home`, `recents`, `read screen`, `open YouTube`, `tap Settings`,
  `tap 540 1200`, `type hello world`, `show numbers` / `number dikhao`,
  `tap 5` / `5 dabao`, `hide numbers`, `notifications`, `volume up`,
  `volume down`, `mute`, `flashlight on`, `flashlight off`,
  `scroll until find Settings`, `open link https://…`,
  `save macro morning open YouTube search news`, `run macro morning`,
  `study mode on`, `note chapter 1 thermodynamics`, `hand over to user`,
  `straight mode`, `human curve`, `orbit arc`, `live mode on`, `live mode off`.
- Hinglish/Indian-English aliases: `tab Settings`, `top Subscribe`, `niche`,
  `upar`, `wapas`, `likho hello`, etc.
- Silence/restart errors keep the pill in `LISTENING` and restart after 150ms;
  the 4s watchdog self-heals a stalled recognizer. The mic stays pinned ON
  until the pill Stop action, notification `STOP MIC`, or the kill switch.
- Multi-step goals run up to 30 steps with Set-of-Mark screenshots, `tap_id`,
  `update_plan`, `zoom_region`, `open_deep_link`, `hand_to_user`, the ad-free
  browser tools, SafetyGate confirmation, `"wo nahi"` correction recovery,
  and a spoken final reply. The pointer arrow glides to taps and swipes.
- Questions/chat get a natural Hindi/Hinglish spoken `reply` (Gemini TTS Aoede
  or Android TTS fallback); mic pauses while speaking and resumes listening.
- Every pinned session is saved locally (user commands, replies, actions) and
  can be viewed in **Chat History**. Last 10 turns are injected as context.
  Protected banking/UPI/password screens pause screenshots and history writes.
- When the SafetyGate confirm panel appears, tap Confirm/Cancel or say
  `"haan"`/`"yes"`/`"ok"`/`"kar do"` or `"nahi"`/`"no"`/`"cancel"`/`"ruko"`.
- In Section 5, configure the **BYOK Provider Engine** (presets or custom Base
  URL + Model ID + API Key), **Save Provider Config**, **Test Provider**, and
  open the **Ad-Free Browser**. Keys are encrypted on-device and never shown.
  Section 5 also has the 1-tap **GUI Grounding** presets (GUI-Owl-1.5,
  UI-TARS-1.5, Open-AutoGLM), the **Gesture mode** switch (Straight / Human
  Curve / Orbit Arc), and Mode A **Gemini Live voice**, Mode B **First-Clause
  streaming TTS** and **0ms live screen vision cache** toggles.
- Add the compact 2×1 dark-glass **Stardive** home screen widget from Section 5
  (`Add Stardive Home Widget`) or the launcher picker. Toggle `Local /mcp
  endpoint ON` and tap `Copy MCP Config` to configure `/mcp`.
- Run the bridge from Termux:

```bash
cd ~/freefall-mobile
cp .env.example .env
chmod 600 .env
# edit .env and add GEMINI_API_KEY_1 / GEMINI_API_KEY_2
python3 brain_bridge.py "scroll down"
python3 brain_bridge.py                    # interactive REPL
python3 brain_bridge.py --dry-run "tap Settings"
python3 brain_bridge.py --voice-loop       # process phrases queued by the pill
```

---

## Architecture

```
  Stardive status-bar pill (OverlayService)      Android phone
        │  SpeechRecognizer (on-device)
        ▼
  POST http://127.0.0.1:8765/voice
        │
  ScreenAgentService (AccessibilityService)  ◄── Accessibility node tree + gestures
        │  SafetyGate (confirm risky taps/types; dry-run supported)
        │  AdFreeAiBrowserActivity (WebView + AdBlocker + JS bridge)
        ▼
  screen actions: read_screen, screenshot, tap_text, tap_xy, tap_id,
                  tap_number, human_tap, human_swipe, scroll, long_press,
                  swipe, scroll_down, scroll_up,
                  scroll_until_found, back, home, recents, notifications,
                  type_text, press_enter, submit_search, open_app, wait,
                  update_plan, zoom_region, open_deep_link, hand_to_user,
                  open_adfree_browser, extract_web_elements, click_web_id,
                  type_web_id
        ▲
        │  loopback HTTP (no Wi-Fi / ADB / root)
  brain_bridge.py (Termux)
        0) instant grammar (local, <1 ms)
        1) primary MCP  ── failover ──►  2) GEMINI_API_KEY_1  ── 429/quota ──►  3) GEMINI_API_KEY_2
```

Termux and the app share the same Android kernel loopback interface, so
nothing needs to be exposed on Wi-Fi or tethered. The Android app itself can
also call the selected BYOK provider directly through `ProviderEngine`
(Gemini REST or any OpenAI-compatible `/chat/completions` endpoint).

## Local agent HTTP API

Binds only to `127.0.0.1:8765`.

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/health` | Open status check: `{"ok":true,"version":"1.2.0","accessibility":true,"dry_run":false,"local_mcp":true,"som_count":0,"plan_steps":0}` |
| `GET` | `/mcp` | Returns the loopback MCP tool/action manifest when the Section 5 Local `/mcp` toggle is ON; HTTP 403 when OFF. |
| `GET` | `/screen` | Bearer token required. Same as `read_screen`: visible labels, bounds, centers, clickable/editable flags. |
| `GET` | `/voice?since=<ts>` | Bearer token required. Poll the last queued non-instant voice transcript. |
| `POST` | `/command` | Bearer token required. Run an action (JSON body). |
| `POST` | `/voice` | Bearer token required. Submit recognized speech; instant commands run immediately, others queue. |

### Actions

| Action | Parameters | Notes |
| --- | --- | --- |
| `read_screen` | none | Visible elements from the active window. |
| `screenshot` | none | Instant system screenshot through `GLOBAL_ACTION_TAKE_SCREENSHOT` (Android 9+). |
| `tap_text` | `text` | Matches text or content-description (exact first, then substring); clicks the clickable ancestor, otherwise taps its center. |
| `tap_xy` | `x`, `y` | Accessibility gesture at pixel coordinates. |
| `tap_id` | `id` | Taps the Set-of-Mark `[id]` clickable element from the annotated screenshot / `elements_line`. |
| `tap_number` | `number` | Taps the numbered overlay badge for that visible clickable element; auto-hides badges. |
| `show_numbers` / `hide_numbers` | none | Shows or hides numbered dark-glass badges on visible clickable accessibility nodes. |
| `scroll_until_found` | `text` | Scrolls down up to 4 times until the text is visible. |
| `notifications` | none | Opens the notification shade (Android 12+ `GLOBAL_ACTION_NOTIFICATIONS`). |
| `volume_up` / `volume_down` / `mute` | none | Adjusts or mutes media stream volume. |
| `flashlight_on` / `flashlight_off` | none | Toggles the rear camera torch via `CameraManager` with safe fallback. |
| `swipe` | `x1`, `y1`, `x2`, `y2`, optional `duration_ms` | Accessibility swipe gesture with cursor trail. |
| `long_press` | `x`, `y`, optional `duration_ms` | Accessibility long-press gesture (450..2000ms). |
| `human_tap` | `x`, `y`, optional `mode` | Human gesture engine tap (`straight` / `human_curve` / `orbit_arc`). |
| `human_swipe` | `x1`, `y1`, `x2`, `y2`, optional `duration_ms`, `mode` | WindMouse/Bezier/arc swipe gesture. |
| `scroll` | optional `direction` (`down`/`up`) | Human gesture engine scroll swipe. |
| `scroll_down` / `scroll_up` | none | `ACTION_SCROLL_FORWARD/BACKWARD` on a scrollable node, falling back to a swipe gesture. |
| `back` / `home` / `recents` | none | Global accessibility actions. |
| `type_text` | `text` | `ACTION_SET_TEXT` on the focused/editable field. |
| `press_enter` / `submit_search` | none | Sends `ACTION_IME_ENTER` on the focused field on API 30+, falling back to clicking a visible Search/Go button. |
| `wait` | `ms` | Sleeps 500..4000ms for loading or animation settle. |
| `open_app` | `app` | Launches an installed app by fuzzy name. |
| `update_plan` | `steps` (max 30), optional `current_step` | Updates the agent self-checklist and progress. |
| `zoom_region` | `x1`, `y1`, `x2`, `y2` | Crops and zooms the region 2x as a JPEG for tiny text. |
| `open_deep_link` | `uri` | Opens an allowed-scheme deep link/URL via `Intent.ACTION_VIEW` (`file:`/`javascript:`/`content:` blocked). |
| `hand_to_user` | optional `reason` | Pauses the task and hands sensitive password/OTP/banking steps to the user. |
| `open_adfree_browser` | `url` | Opens the URL in Stardive's ad-free AI browser. |
| `extract_web_elements` | none | Returns compact numbered interactive DOM elements from the browser page. |
| `click_web_id` | `id` | Clicks element `[id]` from `extract_web_elements`. |
| `type_web_id` | `id`, `text` | Types text into element `[id]` from `extract_web_elements`. |

Common flags: `dry_run` (boolean; default from the app's Dry run switch),
`confirm` (boolean; required for risky actions), and `tainted` (boolean; forces
confirmation before mutating Send/Post/Delete runs). Tap-like actions are
verified ~400ms after execution and return `[TAP_HAD_NO_EFFECT]` when the
UI-tree + active-window signature is unchanged.

```bash
# read screen
curl -s http://127.0.0.1:8765/screen

# dry run: reports what would happen, touches nothing
curl -s -X POST http://127.0.0.1:8765/command \
  -H 'Content-Type: application/json' \
  -d '{"action":"tap_xy","x":540,"y":1200,"dry_run":true}'

# risky target -> requires confirmation
curl -s -X POST http://127.0.0.1:8765/command \
  -H 'Content-Type: application/json' \
  -d '{"action":"tap_text","text":"Pay now"}'
# => {"ok":false,"needs_confirmation":true,"reason":"risky keyword 'pay' ..."}

# after the user confirms
curl -s -X POST http://127.0.0.1:8765/command \
  -H 'Content-Type: application/json' \
  -d '{"action":"tap_text","text":"Pay now","confirm":true}'
```

## Safety gate

- **Risky-word floor**: taps on labels and typed text containing words such as
  `pay`, `payment`, `send`, `submit`, `delete`, `uninstall`, `transfer`,
  `purchase`, `password`, `OTP`, `verification code`, `sign in`, `login`,
  `unsubscribe`, `cancel account` (plus Hindi/Hinglish `paise`, `bhugtan`,
  `pin`, `hatao`, `bhejo`) return `needs_confirmation: true` and do **not**
  execute until called again with `"confirm": true`. Coordinate taps are
  resolved against the smallest labelled element under that point.
- **On-phone confirmation**: risky actions show a Confirm/Cancel panel over
  other apps; Confirm (tap or voice `"haan"`/`"yes"`/`"ok"`/`"kar do"`) sends
  `confirm: true`, while `"nahi"`/`"no"`/`"cancel"`/`"ruko"` aborts.
- **CLI confirmation**: `brain_bridge.py` asks `[y/N]` before risky actions
  (override only with `--yes`).
- **Tainted Send/Post/Delete + countdown**: a 3-second cancellable auto-countdown
  is shown; Banking/UPI/password screens hard-block auto-run and hand control
  back to the user.
- **Sensitive handoff**: password/OTP/banking screens return
  `hand_to_user`/`paused`, pause screenshots and chat writes, and let the user
  finish the step manually.
- **Dry-run**: the app's *Dry run* checkbox (or `dry_run: true` per request)
  returns `would_run` / `would ask` results without dispatching gestures or
  typing.
- Read-only actions (`read_screen`, `back`, `home`, `recents`, scrolling) are
  never gated.

## brain_bridge.py (Termux)

Zero third-party dependencies (Python 3.11+ standard library only).

### Failover tiers

1. **Primary MCP** (`PRIMARY_MCP_CMD`, default: bundled `android_mcp.py`
   local planner). The tool named by `PRIMARY_MCP_TOOL` (default `decide`)
   receives `{"text": "..."}` and returns `{"action": ..., "params": {...}}`.
2. **`GEMINI_API_KEY_1`** — Gemini `generateContent` with a strict JSON action
   prompt plus a compact view of the current screen.
3. **`GEMINI_API_KEY_2`** — used automatically when tier 2 returns HTTP 429,
   `RESOURCE_EXHAUSTED`, quota/rate-limit or any provider error.

Instant commands never touch any tier or key — they parse locally.

### Secrets

- Keys and `SKY_PILOT_TOKEN` are read **only** from `~/freefall-mobile/.env`
  (gitignored).
- Keys are never read from process environment variables, never printed, never
  logged, and never written to git.
- The bridge tightens `.env` permissions to `600` if they are looser.
- Errors from Gemini are redacted before display.
- App-side BYOK provider keys are stored encrypted with Android Keystore
  AES/GCM/NoPadding via `SecureVault` and are never logged.

```env
GEMINI_API_KEY_1=...
GEMINI_API_KEY_2=...
GEMINI_MODEL=gemini-2.5-flash
SKY_PILOT_TOKEN=...   # tap "Copy Local Token" in the app's Section 5
PRIMARY_MCP_TOOL=decide
# PRIMARY_MCP_CMD=python3 /path/to/primary_mcp_server.py
# STARDRIVE_DEVICE_URL=http://127.0.0.1:8765
```

### CLI

```text
python3 brain_bridge.py [text ...] [--dry-run] [--yes] [--json]
                        [--health] [--screen] [--voice-loop] [--url URL]
python3 brain_bridge.py --version
```

With no text it opens an interactive REPL (`:read`, `:health`, `:dry`, `:live`,
`:voice`, `:help`, `:quit`). `--voice-loop` polls the phone pill every second
and runs whatever non-instant phrases were spoken.

## MCP server (`android_mcp.py`)

Zero-dependency MCP stdio server (v1.2.0, HTTP transport to the app):

```bash
python3 ~/freefall-mobile/android_mcp.py            # MCP stdio server
python3 ~/freefall-mobile/android_mcp.py --health   # connectivity check
```

Tools: `phone_health`, `read_screen`, `screenshot`, `tap_text`, `tap_xy`,
`tap_id`, `tap_number`, `long_press`, `scroll_down`, `scroll_up`,
`scroll_until_found`, `back`, `home`, `recents`, `notifications`,
`show_numbers`, `hide_numbers`, `type_text`, `press_enter`, `submit_search`,
`wait`, `open_app`, `update_plan`, `zoom_region`, `open_deep_link`,
`hand_to_user`, `open_adfree_browser`, `extract_web_elements`, `click_web_id`,
`type_web_id`, `human_tap`, `human_swipe`, `scroll`, `volume_up`,
`volume_down`, `mute`, `flashlight_on`,
`flashlight_off`, `instant_cmd`, `decide`.

Mutation tools default to `dry_run: true` and require `confirm: true` for risky
targets (enforced again by the app). Point OpenCode/Antigravity or any MCP
client at the command above.

## Building locally

Requirements: JDK 17 and Android SDK platform 34 (compileSdk 34, minSdk 26).

```bash
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Optional signed release (never commit keystores or passwords):

```bash
export STARDRIVE_KEYSTORE_FILE=/absolute/path/release.keystore
export STARDRIVE_KEYSTORE_PASSWORD=...
export STARDRIVE_KEY_ALIAS=...
export STARDRIVE_KEY_PASSWORD=...
./gradlew assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk
```

The app has **no third-party Gradle dependencies** (plain `android.*` APIs),
so builds are small and fast.

## Tests

```bash
python3 -m py_compile brain_bridge.py android_mcp.py
python3 -m unittest discover -s tests -v
```

`tests/test_smoke.py` covers instant commands, Hinglish aliases, macros, study
mode, deep links, safety gate and v1.1 browser actions. `tests/test_guards.py`
covers removed MediaProjection/InkOverlay refs, MATCH_PARENT overlay
touchability, the Volume Down kill switch, exact pill/icon specs, ad-blocker
URL matching, BYOK provider URL/config builders, rebrand/version and XML
well-formedness.

## CI / APK download

`.github/workflows/build_apk.yml` runs on pushes to `main`, pull requests and
`workflow_dispatch`:

1. Python syntax + v1.2.0 smoke tests and unit tests.
2. APK build on `ubuntu-latest` with JDK 17 and the Android SDK. If all four
   repository secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`,
   `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD` are configured, it decodes the
   keystore to an ephemeral runner temp file and builds a signed release APK
   (`assembleRelease`); otherwise it falls back cleanly to the debug APK
   (`assembleDebug`).
3. Uploads artifact `stardive-v1.2.0-signed-release-apk` or
   `stardive-v1.2.0-debug-apk`.
4. On `main` / manual runs, publishes the selected `stardive-v1.2.0-*.apk` to
   the **v1.2.0** GitHub Release for direct public download.

## Repository layout

```text
freefall-mobile/
├── .github/workflows/build_apk.yml
├── .env.example            # committed template (no secrets)
├── .gitignore              # ignores .env, build outputs, APKs
├── android_mcp.py          # MCP stdio server v1.2.0 (HTTP transport)
├── brain_bridge.py         # Termux bridge: instant + 3-tier failover
├── tests/
│   ├── test_smoke.py       # Python smoke tests
│   ├── test_guards.py      # Static safety/rebrand/adblock/provider guards
│   └── test_v120_features.py  # WindMouse, First-Clause TTS, 0-1000 parser, orb guard
├── app/
│   ├── build.gradle
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/freefall/mobile/
│       │   ├── MainActivity.java
│       │   ├── OverlayService.java
│       │   ├── StatusBarIslandOverlay.java
│       │   ├── VoiceWaveIconView.java
│       │   ├── AdBlocker.java
│       │   ├── AdFreeAiBrowserActivity.java
│       │   ├── ProviderEngine.java
│       │   ├── PointerOverlay.java
│       │   ├── NumberOverlay.java
│       │   ├── StardiveTileService.java
│       │   ├── SkyPilotTileService.java   # deprecated alias
│       │   ├── HumanGestureEngine.java
│       │   ├── GuiCoordinateParser.java
│       │   ├── LiveScreenCache.java
│       │   ├── FastVadStreamingVoice.java
│       │   ├── LiveAudioSocketClient.java
│       │   ├── SkyPilotWidgetProvider.java
│       │   ├── ScreenAgentService.java
│       │   ├── SafetyGate.java
│       │   ├── InstantCommands.java
│       │   ├── GeminiClient.java
│       │   ├── AgentRunner.java
│       │   ├── VoiceSpeaker.java
│       │   ├── SecureVault.java
│       │   ├── AgentClient.java
│       │   ├── Prefs.java
│       │   ├── ProVoiceTyping.java
│       │   ├── ScreenJournal.java
│       │   ├── SearchQueryExtractor.java
│       │   ├── StudyNotes.java
│       │   └── VoiceMacros.java
│       └── res/            # strings, icons, widget layout, accessibility config
├── build.gradle / settings.gradle / gradle.properties
├── gradle/wrapper/ + gradlew + gradlew.bat
└── LICENSE (MIT)
```

## Security notes

- The agent endpoint listens only on `127.0.0.1:8765`, never on Wi-Fi or
  cellular interfaces.
- Debug APK is debug-signed; release APKs are signed only in CI from ephemeral
  decoded keystore secrets. Never commit keystores (`*.keystore`, `*.jks` are
  gitignored) or passwords; install APKs only on your own device.
- `.env` is ignored by git; rotate any key pasted elsewhere.
- Provider API keys are encrypted at rest with Android Keystore
  AES/GCM/NoPadding, are never logged or displayed, and are redacted from error
  messages.
- The Accessibility service is powerful by design; grant it only on devices you
  control and keep the Dry run switch on during testing. The status-bar pill is
  the only floating overlay; full-screen helper overlays are strictly
  non-touchable, and the 3× Volume Down kill switch removes all overlays.

## License

MIT © 2026 Stardive contributors. Patterns inspired by the Freefall project
(MIT).
