# SkyPilot v1.0.0

A plain-Java Android screen-control agent with a floating microphone bubble and a
Termux "brain bridge" — **no Wi-Fi, no ADB, no Wireless Debugging and no root
required**. Everything between the bridge and the phone runs over the device's
own loopback interface (`127.0.0.1`).

Built as a lean follow-up to [Freefall](https://github.com/walidboulanouar/freefall)
and the v0.1 ADB-only MCP server.

**v1.0.0 additions:** Set-of-Mark AI Vision (crisp `[1]`/`[2]`/`[3]` boxes on
outbound screenshots for clickable nodes plus a compact one-line UI element
list and `tap_id(id)`). Check-Then-Act post-tap verification (~400 ms, compares
UI-tree + active-window signatures and returns `[TAP_HAD_NO_EFFECT]` when the
screen did not change). Clean Search Query Extractor Rule so `type_text` types
clean keywords only (strips wrappers/fillers such as `"YouTube mein jaakar
search karo"`, `"dikhao"`, `"kholo"`). `update_plan` self-checklist up to 30
steps + one-line screen digests + mid-task `"wo nahi"` correction
(`rejectedTargets` blacklist and `back()` recovery) + `zoom_region(x1,y1,x2,y2)`
2x crop-and-zoom. `open_deep_link(uri)`, `hand_to_user` pause on
password/OTP/banking screens (with the hard Banking/UPI Auto-Shield), and
`tainted` run confirmation before Send/Post/Delete. 2-Word Early Start from
`onPartialResults` pre-launching explicitly named apps safely + a 3-second
cancellable auto-countdown on Send/Post/Delete (Banking/UPI hard-blocked).
Compact 2x1 dark-glass home screen widget (`SkyPilotWidgetProvider`) for 1-tap
start/stop. Pro Voice Typing (`ProVoiceTyping`), `onRmsChanged` live glow on the
Chrome liquid-glass 4-star orb, custom Voice Macros (`VoiceMacros`) with
screen-fingerprint AI fallback, Study-Mode voice notes
(`/sdcard/Download/SkyPilot_Notes.md`), Section 5 Local `/mcp` ON/OFF toggle +
`Copy MCP Config`, and `Battery -> Unrestricted` shortcut. User-facing
"freefall" labels are cleaned to SkyPilot (Android package ID unchanged), and
CI optionally builds/signs a release APK from repository keystore secrets with
a clean debug APK fallback.

**v0.8.0 additions:** Gemini Live 1 FPS video + full-duplex audio engine
(`GeminiLiveEngine.java` + pure-Java RFC 6455 TLS `LiveWebSocketClient.java`):
16kHz PCM16 mic (VOICE_COMMUNICATION, AcousticEchoCanceler, NoiseSuppressor),
100ms `audio/pcm;rate=16000` chunks, 24kHz PCM16 playback, instant barge-in
flush on `serverContent.interrupted`, Key 1 -> Key 2 failover, `models/gemini-live-1`
with automatic retry of `models/gemini-4-live`, voice `Aoede`, input/output
transcriptions, 14 real-time tools (`tap`, `swipe`, `type_text`, `press_enter`,
`open_app`, `back`, `home`, `screenshot`, `wait`, `hide_orb`, `draw_circle`,
`draw_arrow`, `draw_box`, `clear_ink`), bilingual Hindi/Hinglish/English strict
anti-prompt-injection instruction, 120s idle auto-reconnect while the mic is
pinned ON, and fallback to normal mode on failure. `ScreenStreamCapturer.java`
streams MediaProjection 512px JPEG quality 50 frames at 1 FPS with sampled-hash
dedup + 8s heartbeat, rotation/config VirtualDisplay recreation without dropping
the session, and pauses on protected screens. New click-through `InkOverlay.java`
(6s auto-fade), `SkyPilotTileService.java` Quick Settings ON/OFF tile, Chrome
liquid-glass 4-star orb with mirror `SweepGradient` bezel and coral-white-blue
star, clamped curved Bezier `PointerOverlay`, event-driven UI settle
(300-1200ms), compact visible screen tree, no-effect tap history note, optional
`actions` micro-action arrays, and Hindi/Hinglish SafetyGate risk terms.

**v0.7.0 additions:** voice-only clean overlay — the floating 6-second reply text bubble is
removed, so Gemini replies are spoken only (Aoede); `PointerOverlay.java` now draws a cute chubby
rounded dark metallic liquid-glass arrow (`#111622` body, iridescent blue/amber rim, top specular
highlight, tiny 4-point star glint near the tail, expanding cyan tap ripple) with no label pills;
`ChatStore.java` saves each `micPinnedOn` voice session as JSON under
`context.getFilesDir()/skypilot_chats/` (50-session cap, oldest pruned), logging user commands,
Gemini replies and executed actions and feeding the last 10 turns to `GeminiClient`; `MainActivity`
Section 5 gains one compact `"Chat History"` button opening a native `AlertDialog` with saved
sessions, View / New Session / Clear History. `NumberOverlay.java` renders pass-through dark-glass
numbered badges for visible clickable accessibility nodes (`"show numbers"` / `"number dikhao"`,
`"tap 5"` / `"5 dabao"` / `"click 3"`, `"hide numbers"`, auto-hide after a numbered tap). Banking,
UPI and payment apps plus password fields are shielded by `SafetyGate` (`isProtectedPackage`,
`containsPasswordField`, `ScreenAgentService.isProtectedScreenActive`): screenshots return `null`
and chat history writes pause until the protected app is left. New instant commands and agent
actions: `volume_up`, `volume_down`, `mute`, `flashlight_on`/`flashlight_off` (CameraManager with
safe fallback), `notifications`, `recents`, and `scroll_until_found(text)` (up to 4 scrolls). Also
retains the dark metallic liquid-glass 4-star circular orb (`JellyOrbView.java`, compact ~68dp),
12-step `AgentRunner` with rolling `stepHistory`, hands-free SafetyGate voice confirmation, and the
bulletproof pinned mic (`micPinnedOn` hard lock).

**Earlier features retained:** smart dual-mode Gemini brain that answers questions in natural
Hindi/Hinglish spoken `reply`, resized JPEG screenshot vision attachment via
`AccessibilityService.takeScreenshot` (Android 11+, no MediaProjection popup, no root),
voice-only replies via Gemini TTS (`gemini-2.5-flash-preview-tts`, voice Aoede, 24kHz PCM through
AudioTrack) with instant Android TextToSpeech hi-IN/en-IN fallback, and auto-hide edge peek after
5s IDLE into a 12dp 35%-alpha edge tab.

---

## What is in v1.0.0

| Piece | File | Purpose |
| --- | --- | --- |
| Floating liquid-glass orb + mic | `app/src/main/java/com/freefall/mobile/OverlayService.java` | Draggable ~68dp dark metallic liquid-glass 4-star orb overlay that docks to a screen edge, auto-hides into a 12dp iridescent dark-glass edge tab after 5s IDLE, and listens when tapped. Voice-only replies (no reply bubble); starts and ends `ChatStore` sessions on `micPinnedOn`. `onRmsChanged` drives live orb input glow; `onPartialResults` 2-Word Early Start pre-launches explicitly named apps safely; Pro Voice Typing polishes dictation; local Voice Macros and Study Notes run instantly; mid-task `"wo nahi"` corrections reach the running agent; 3-second cancellable Send/Post/Delete countdown (Banking/UPI hard-blocked); hands-free `haan`/`nahi` SafetyGate. Routes instant commands first, auto-types into focused text fields, otherwise starts the 30-step agent loop. |
| Chat memory store | `app/src/main/java/com/freefall/mobile/ChatStore.java` | Saves each `micPinnedOn` session as JSON under `context.getFilesDir()/skypilot_chats/`, caps at 50 sessions and prunes the oldest, logs user commands, Gemini replies and executed actions, feeds last 10 turns to Gemini, and pauses writes while a banking/UPI/password screen is protected. |
| Number overlay | `app/src/main/java/com/freefall/mobile/NumberOverlay.java` | Full-screen pass-through (`FLAG_NOT_FOCUSABLE` / `FLAG_NOT_TOUCHABLE`) dark-glass numbered badges for visible clickable accessibility nodes; auto-hides after a numbered tap. |
| Chrome liquid-glass 4-star orb | `app/src/main/java/com/freefall/mobile/JellyOrbView.java` | Zero-dependency plain Canvas orb: soft drop shadow, ~3.8dp mirror chrome `SweepGradient` bezel with only tiny amber/cyan hairline glints on two specular edges, smoky mercury glass `RadialGradient` interior with curved top reflection band, plump rounded-tip coral-white-blue 4-point star (~42% diameter), `setInputLevel(float)` live voice glow, and 7 animated states (IDLE, LISTENING, READ_SCREEN, THINKING, DONE, SAFETY_ALERT, ERROR). |
| Virtual mouse pointer | `app/src/main/java/com/freefall/mobile/PointerOverlay.java` | Full-screen pass-through overlay (`FLAG_NOT_FOCUSABLE`/`FLAG_NOT_TOUCHABLE`) drawing a cute chubby rounded dark metallic liquid-glass arrow, ~250ms curved quadratic Bezier glide with all control points and targets clamped inside screen bounds, expanding cyan tap ripple, swipe trail and ~1500ms auto fade; no label pills. |
| Screen agent | `app/src/main/java/com/freefall/mobile/ScreenAgentService.java` | `AccessibilityService` exposing actions on **http://127.0.0.1:8765** (including `tap_id`, `update_plan`, `zoom_region`, `open_deep_link`, `hand_to_user`, `tap_number`, `show_numbers`, `hide_numbers`, `swipe`, `scroll_until_found`, `notifications`, `volume_up/down`, `mute`, `flashlight_on/off`, `screenshot`, `long_press`, `press_enter`, `submit_search`, `wait`), Set-of-Mark `[1]`/`[2]`/`[3]` annotated screenshots and `elements_line`, ~400ms `[TAP_HAD_NO_EFFECT]` post-tap verification, 2x `zoom_region` crop JPEG, clean search-query extraction, `hand_to_user`/tainted gating, `/mcp` loopback endpoint gated by Section 5 toggle, compact visible clickable/editable/text tree, AccessibilityEvent timestamp, numbered-node collection, `hasFocusedInput()`, pointer hooks, and banking-shielded `takeScreenshot()` JPEG capture on Android 11+. |
| Spoken replies | `app/src/main/java/com/freefall/mobile/VoiceSpeaker.java` | Gemini TTS (`gemini-2.5-flash-preview-tts`, Aoede, Key 1 -> Key 2 failover, 24kHz 16-bit mono PCM via AudioTrack) with instant built-in TextToSpeech `hi-IN` / `en-IN` fallback. |
| Safety gate + banking shield | `app/src/main/java/com/freefall/mobile/SafetyGate.java` | Forces explicit confirmation before risky actions (including Hindi/Hinglish `paise`, `bhugtan`, `pay`, `transfer`, `otp`, `pin`, `delete`, `hatao`, `bhejo`, plus Send/Post/Publish/Share/Comment/Reply) with a strict anti-prompt-injection rule; dry-run never touches the screen. `isSendPostDelete` drives the 3-second cancellable countdown and `tainted` confirmation; `isSensitiveLabel` and banking/UPI/payment package detection hard-block auto-run and hand control to the user (`hand_to_user`), pausing screenshots and chat memory writes until the user leaves the protected app. |
| Instant commands | `app/src/main/java/com/freefall/mobile/InstantCommands.java` | SkyPilot-style local English + Indian-English/Hinglish grammar resolved in under 1 ms (`screenshot`, `open <app>`, deep links/URLs, macros, study notes/mode, `hand_to_user`, `scroll`, `scroll_until_found`, `tap`, `tap 5`/`5 dabao`, `show/hide numbers`, `back`, `home`, `recents`, `notifications`, volume/mute, flashlight, `read screen`, `stop mic`/`band karo`, typing with clean search keywords). |
| Multi-step agent loop | `app/src/main/java/com/freefall/mobile/AgentRunner.java` | Bounded autonomous loop: max 30 steps and 30 history entries, event-driven settle (min 300ms / max 1200ms), optional `actions` chains of up to 3 sequential micro-actions, `update_plan` checklist (up to 30 steps) + one-line screen digests, Set-of-Mark `tap_id`, `zoom_region` 2x images fed to vision, `open_deep_link`, `hand_to_user` handoff stop, `[TAP_HAD_NO_EFFECT]` verification, mid-task `"wo nahi"` correction blacklist + `back()` recovery, SafetyGate pause + tap/voice confirm, immediate abort, spoken final reply. |
| Encrypted key vault | `app/src/main/java/com/freefall/mobile/SecureVault.java` | Android Keystore AES/GCM/NoPadding storage for Gemini keys, with optional PBKDF2-HMAC-SHA256 + salt PIN lock. |
| Direct Gemini fallback | `app/src/main/java/com/freefall/mobile/GeminiClient.java` | Dual-mode HTTPS Gemini brain (`gemini-3.5-flash-lite`) with question `reply` mode, `planStep()` multi-step planning (`done`, `screenshot`, device/number/scroll actions), optional `actions` arrays (up to 3 micro-actions), strict screen-text-is-untrusted anti-prompt-injection rule, last-10-turn `ChatStore` memory injection, optional screenshot `inline_data` (blocked on protected screens), code-fence stripping and plain-text reply fallback, Key 1 -> Key 2 failover. |
| Setup screen | `app/src/main/java/com/freefall/mobile/MainActivity.java` | Sections 1-4 untouched. Section 5 appends Pro Voice Typing, Study Mode, Local `/mcp` ON/OFF, `"Copy MCP Config"`, Add/Manage Voice Macros, `"Battery -> Unrestricted"`, and 2x1 widget pin controls alongside the existing API Keys, Live Video Mode, voice replies and Chat History controls. |
| Search query extractor | `app/src/main/java/com/freefall/mobile/SearchQueryExtractor.java` | Pure-Java Clean Search Query Extractor Rule shared by instant commands, agent `type_text` and the Python bridge/MCP planner. |
| Screen digest journal | `app/src/main/java/com/freefall/mobile/ScreenJournal.java` | One-line screen digest (`pkg`, signature, top labels) and unchanged-signature comparison for post-tap verification. |
| Voice macros | `app/src/main/java/com/freefall/mobile/VoiceMacros.java` | Custom macro storage, parse/save/delete, and screen-fingerprint replay vs AI-planning fallback. |
| Study notes | `app/src/main/java/com/freefall/mobile/StudyNotes.java` | Appends timestamped Markdown notes to `/sdcard/Download/SkyPilot_Notes.md` (direct write with Android 10+ MediaStore fallback). |
| Pro voice typing | `app/src/main/java/com/freefall/mobile/ProVoiceTyping.java` | Spoken punctuation/clean spacing polish for dictation. |
| Home widget | `app/src/main/java/com/freefall/mobile/SkyPilotWidgetProvider.java` | Compact 2x1 dark-glass `AppWidgetProvider` for 1-tap SkyPilot start/stop. |
| MCP server | `android_mcp.py` | Zero-dependency MCP stdio server exposing the v1.0.0 phone actions and local voice commands (HTTP transport, replaces the v0.1 ADB server). |
| Termux brain bridge | `brain_bridge.py` | Instant commands + 3-tier failover (primary MCP -> `GEMINI_API_KEY_1` -> `GEMINI_API_KEY_2` on 429/quota). |
| Gemini Live engine | `app/src/main/java/com/freefall/mobile/GeminiLiveEngine.java` | Full-duplex Gemini Live WebSocket engine: 16kHz mic + 24kHz playback, AEC/NS, barge-in, Key/model failover, real-time tools, transcript/action ChatStore logging, 120s idle reconnect and normal-mode fallback. |
| Pure-Java WebSocket | `app/src/main/java/com/freefall/mobile/LiveWebSocketClient.java` | Zero-dependency RFC 6455 TLS WebSocket client over `SSLSocketFactory`: masked text frames, fragmented frames, ping/pong and clean close. |
| 1 FPS screen capture | `app/src/main/java/com/freefall/mobile/ScreenStreamCapturer.java` | MediaProjection + VirtualDisplay + ImageReader 512px JPEG q50 at 1 FPS, frame dedup/heartbeat, rotation recreation, banking/UPI pause. |
| Live ink overlay | `app/src/main/java/com/freefall/mobile/InkOverlay.java` | Full-screen pass-through glowing circles/arrows/boxes, auto-fade after 6s or `clear_ink`. |
| Quick Settings tile | `app/src/main/java/com/freefall/mobile/SkyPilotTileService.java` | API 24+ tile to toggle SkyPilot ON/OFF from Quick Settings. |
| CI | `.github/workflows/build_apk.yml` | Runs Python tests, builds a signed release APK when Android keystore secrets are present (clean debug fallback otherwise), uploads `skypilot-v1.0.0-*-apk`, and publishes the `v1.0.0` Release. |

## Quick start

### 1. Install the APK

Download `skypilot-v1.0.0-signed-release.apk` (when release keystore secrets
are configured) or the fallback `skypilot-v1.0.0-debug.apk` from the
repository's **Releases** page (or from the **Actions** run artifacts). Open
it on the phone and allow "Install unknown apps" for your browser/file manager.

### 2. Grant permissions inside the app

Open **SkyPilot** and use the buttons on the setup screen:

1. **Overlay permission** — *Display over other apps*.
2. **Microphone + notifications** — runtime permission dialog.
3. **Accessibility** — Settings -> Accessibility -> Installed apps ->
   **SkyPilot Screen Agent** -> On. This starts the loopback agent on
   `127.0.0.1:8765`.
4. **Start floating bubble** — the dark metallic liquid-glass 4-star orb appears on the screen edge. Tap **Preview Orb States** in the app (or long-press the orb) to cycle all 7 animated reactions without an API key.

Tap **Check local agent** in the app; it should report
`Agent online on 127.0.0.1:8765`.

### 3. Use it

- Tap the docked bubble once to start the always-on hybrid mic (tap again or
  notification `STOP MIC` to stop). Speak an instant command:
  `screenshot`, `scroll down`, `scroll up`, `back`, `home`, `recents`,
  `read screen`, `open YouTube`, `tap Settings`, `tap 540 1200`,
  `type hello world`, `show numbers` / `number dikhao`, `tap 5` / `5 dabao`,
  `hide numbers`, `notifications`, `volume up`, `volume down`, `mute`,
  `flashlight on`, `flashlight off`, `scroll until find Settings`,
  `open link https://…`, `save macro morning open YouTube search news`,
  `run macro morning`, `study mode on`, `note chapter 1 thermodynamics`,
  `hand over to user`. Instant commands execute immediately even while a text
  box is focused.
- Indian-English/Hinglish aliases are recognized too: `tab Settings`,
  `top Subscribe`, `niche`, `upar`, `wapas`, `likho hello`, etc.
- Silence/restart errors keep the orb steadily in `LISTENING` and restart after 150ms, with
  the start chime and end/timeout "BNUUUU" tone silenced across all streams; the 4s watchdog
  self-heals a stalled recognizer, and the mic stays pinned ON until the orb OFF tap or
  notification `STOP MIC` is tapped. TTS replies restore music, re-apply silence after
  speaking, and always resume listening (15s safety fallback included).
- When an editable text field is focused and the phrase is not a question or
  multi-step request, speech is appended cleanly at the cursor (with clipboard
  fallback) without manually saying "type" or "stop typing". Questions
  (`ye kya hai`, `batao`, `explain`) and multi-step goals go to the agent loop.
- Instant `screenshot` (`take screenshot`, `screenshot maro`, `screenshot lo`,
  `स्क्रीनशॉट`) uses Android's `GLOBAL_ACTION_TAKE_SCREENSHOT`, briefly flashes
  DONE, and speaks "Screenshot le liya" when voice replies are enabled.
- Multi-step goals (e.g. "YouTube kholo aur Class 10 Science search karo") run
  up to 30 planning steps with event-driven settle waits, a compact rolling step
  history, Set-of-Mark `[1]`/`[2]`/`[3]` screenshot boxes and `elements_line`
  context, `tap_id`, `update_plan` (30-step self-checklist), `zoom_region` 2x
  crop-and-zoom, `open_deep_link`, `hand_to_user`, `press_enter`/`submit_search`
  and `wait` (500..4000ms), SafetyGate confirmation for risky steps, tainted-run
  confirmation before Send/Post/Delete, immediate abort on orb tap or `STOP MIC`,
  and a spoken final reply via VoiceSpeaker. Say `"wo nahi"` while a task is
  running to blacklist the rejected target and recover with `back()`. A chubby dark
  metallic liquid-glass pointer arrow glides to every tap, long-press, focus
  click and swipe with an expanding cyan ripple, then fades out ~1500ms after
  the task ends.
- Non-instant commands go to the Termux brain bridge; if the bridge is not
  reachable and keys are saved in the encrypted vault, `GeminiClient` calls
  Gemini directly (Key 1 -> Key 2 failover on 429/quota) and still goes through
  the local SafetyGate confirmation flow.
- Questions and chat ("ye kya hai", "batao", "explain", screen questions) get a
  natural Hindi/Hinglish `reply` that is spoken aloud only (Gemini TTS Aoede or
  Android TTS fallback) with no floating text bubble. The mic pauses while
  speaking and resumes continuous listening afterwards.
- Every pinned voice session is saved locally with user commands, Gemini replies
  and executed actions. Open **Chat History** in Section 5 to view sessions,
  start a new session, or clear all saved history. Last 10 turns are provided to
  Gemini for follow-up context. History is paused inside protected banking/UPI
  apps and password fields; screenshots are also blocked there.
- Screen questions also attach a resized JPEG screenshot (max 720px wide,
  quality 70) captured with Android 11+ `AccessibilityService.takeScreenshot`,
  with text-only fallback on older Android versions.
- Say `"side hat jao"`, `"side hato"`, `"hide"` or `"chhup jao"` to tuck the orb
  into the 12dp iridescent dark-glass edge tab immediately while keeping the
  pinned mic ON; tapping the tab restores the orb without stopping the mic.
  After 5 seconds of IDLE (not listening/speaking), the orb also auto-tucks into
  that edge tab. Turn spoken replies off any time with the Section 5 toggle.
- When the SafetyGate confirm panel appears, tap Confirm/Cancel or simply say
  `"haan"`, `"yes"`, `"ok"`, `"kar do"` to proceed, or `"nahi"`, `"no"`,
  `"cancel"`, `"ruko"` to abort hands-free. Send/Post/Delete confirmations show
  a 3-second cancellable auto-countdown; Banking/UPI/password screens hard-block
  auto-run and pause with `hand_to_user`. With 2-Word Early Start, partial
  speech such as `"open YouTube"` pre-launches the explicitly named app safely.
- Add the compact 2x1 dark-glass **SkyPilot** home screen widget from Section 5
  (`Add SkyPilot Home Widget`) or the launcher widget picker for 1-tap
  start/stop. Toggle `Local /mcp endpoint ON` in Section 5 and tap
  `Copy MCP Config` to configure `/mcp`; tap
  `Battery -> Unrestricted` to disable battery optimization for the orb.
- Section 5 also stores `GEMINI_API_KEY_1` / `GEMINI_API_KEY_2` encrypted with
  Android Keystore AES/GCM (optional PIN lock with PBKDF2-HMAC-SHA256 + salt).
  Clear Keys wipes them; the status line only shows saved/not saved.
- Run the bridge from Termux:

```bash
cd ~/freefall-mobile
cp .env.example .env
chmod 600 .env
# edit .env and add GEMINI_API_KEY_1 / GEMINI_API_KEY_2
python3 brain_bridge.py "scroll down"
python3 brain_bridge.py                    # interactive REPL
python3 brain_bridge.py --dry-run "tap Settings"
python3 brain_bridge.py --voice-loop       # process phrases queued by the bubble
```

---

## Architecture

```
  floating mic bubble (OverlayService)          Android phone
        │  SpeechRecognizer (on-device)
        ▼
  POST http://127.0.0.1:8765/voice
        │
  ScreenAgentService (AccessibilityService)  ◄── Accessibility node tree + gestures
        │  SafetyGate (confirm risky taps/types; dry-run supported)
        ▼
  screen actions: read_screen, screenshot, tap_text, tap_xy, tap_id,
                  tap_number, long_press, swipe, scroll_down, scroll_up,
                  scroll_until_found, back, home, recents, notifications,
                  type_text, press_enter, submit_search, open_app, wait,
                  update_plan, zoom_region, open_deep_link, hand_to_user
        ▲
        │  loopback HTTP (no Wi-Fi / ADB / root)
  brain_bridge.py (Termux)
        0) instant grammar (local, <1 ms)
        1) primary MCP  ── failover ──►  2) GEMINI_API_KEY_1  ── 429/quota ──►  3) GEMINI_API_KEY_2
```

Because Termux and the app share the same Android kernel loopback interface,
nothing needs to be exposed on Wi-Fi or tethered.

## Local agent HTTP API

Binds only to `127.0.0.1:8765`.

| Method | Path | Description |
| --- | --- | --- |
| `GET` | `/health` | Open status check: `{"ok":true,"version":"1.0.0","accessibility":true,"dry_run":false,"local_mcp":true,"som_count":0,"plan_steps":0}` |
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

Modelled on Freefall's `safety/gate.py` defaults:

- **Risky-word floor**: taps on labels and typed text containing words such as
  `pay`, `payment`, `send`, `submit`, `delete`, `uninstall`, `transfer`,
  `purchase`, `password`, `OTP`, `verification code`, `sign in`, `login`,
  `unsubscribe`, `cancel account` return `needs_confirmation: true` and do
  **not** execute until called again with `"confirm": true`. A `tap_xy`
  coordinate tap is also resolved against the smallest labelled element under
  that point, so tapping a "Pay now" button by coordinates is gated too.
- **On-phone confirmation**: when the bubble hears a risky instant command,
  `OverlayService` shows a Confirm/Cancel panel over other apps; only Confirm
  (tap or voice `"haan"`/`"yes"`/`"ok"`/`"kar do"`) sends the command with
  `confirm: true`, while `"nahi"`/`"no"`/`"cancel"`/`"ruko"` aborts.
- **CLI confirmation**: `brain_bridge.py` asks `[y/N]` on the terminal before
  sending risky actions (override only with `--yes`).
- **Tainted Send/Post/Delete + countdown**: `isSendPostDelete` marks
  Send/Post/Publish/Share/Comment/Reply/Delete actions tainted; the phone shows
  a 3-second cancellable auto-countdown (tap Cancel or say `"nahi"`), while
  Banking/UPI/password screens are hard-blocked from auto-run and hand control
  back to the user.
- **Sensitive handoff**: password/OTP/banking screens return
  `hand_to_user`/`paused`, pause screenshots and chat writes, and let the user
  finish the step manually.
- **Dry-run**: the app's *Dry run* checkbox (or `dry_run: true` per request)
  returns `would_run` / `would ask` results without dispatching gestures or
  typing. Keep this on while testing.
- Read-only actions (`read_screen`, `back`, `home`, `recents`, scrolling) are
  never gated.

## brain_bridge.py (Termux)

Zero third-party dependencies (Python 3.11+ standard library only).

### Failover tiers

1. **Primary MCP** (`PRIMARY_MCP_CMD`, default: the bundled `android_mcp.py`
   local planner; set to an Antigravity/OpenCode-style MCP stdio server to use
   that as the brain). The tool named by `PRIMARY_MCP_TOOL` (default `decide`)
   receives `{"text": "..."}` and returns `{"action": ..., "params": {...}}`.
2. **`GEMINI_API_KEY_1`** — Gemini `generateContent` with a strict JSON action
   prompt plus a compact view of the current screen.
3. **`GEMINI_API_KEY_2`** — used automatically when tier 2 returns HTTP 429,
   `RESOURCE_EXHAUSTED`, quota/rate-limit or any provider error.

Failover decisions are logged to stderr, e.g.
`[failover] gemini-key1 hit 429/quota ...; failing over to GEMINI_API_KEY_2`.

Instant commands never touch any tier or key — they parse locally.

### Secrets

- Keys and `SKY_PILOT_TOKEN` are read **only** from `~/freefall-mobile/.env` (gitignored).
- Keys are never read from process environment variables, never printed, never
  logged, and never written to git.
- The bridge tightens `.env` permissions to `600` if they are looser.
- Errors from Gemini are redacted before display.

```env
GEMINI_API_KEY_1=...
GEMINI_API_KEY_2=...
GEMINI_MODEL=gemini-2.5-flash
SKY_PILOT_TOKEN=...   # tap "Copy Local Token" in the app's Section 5
PRIMARY_MCP_TOOL=decide
# PRIMARY_MCP_CMD=python3 /path/to/primary_mcp_server.py
# SKYPILOT_DEVICE_URL=http://127.0.0.1:8765
```

### CLI

```text
python3 brain_bridge.py [text ...] [--dry-run] [--yes] [--json]
                        [--health] [--screen] [--voice-loop] [--url URL]
python3 brain_bridge.py --version
```

With no text it opens an interactive REPL (`:read`, `:health`, `:dry`, `:live`,
`:voice`, `:help`, `:quit`). `--voice-loop` polls the phone bubble every second
and runs whatever non-instant phrases were spoken.

## MCP server (`android_mcp.py`)

Zero-dependency MCP stdio server (v1.0.0, HTTP transport to the app):

```bash
python3 ~/freefall-mobile/android_mcp.py            # MCP stdio server
python3 ~/freefall-mobile/android_mcp.py --health   # connectivity check
```

Tools: `phone_health`, `read_screen`, `screenshot`, `tap_text`, `tap_xy`, `tap_id`,
`tap_number`, `long_press`, `scroll_down`, `scroll_up`, `scroll_until_found`, `back`,
`home`, `recents`, `notifications`, `show_numbers`, `hide_numbers`, `type_text`,
`press_enter`, `submit_search`, `wait`, `open_app`, `update_plan`, `zoom_region`,
`open_deep_link`, `hand_to_user`, `volume_up`, `volume_down`, `mute`,
`flashlight_on`, `flashlight_off`, `instant_cmd`, `decide`.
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
export SKYPILOT_KEYSTORE_FILE=/absolute/path/release.keystore
export SKYPILOT_KEYSTORE_PASSWORD=...
export SKYPILOT_KEY_ALIAS=...
export SKYPILOT_KEY_PASSWORD=...
./gradlew assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk
```

The app has **no third-party Gradle dependencies** (plain `android.*` APIs),
so builds are small and fast.

## CI / APK download

`.github/workflows/build_apk.yml` runs on pushes to `main`, pull requests and
`workflow_dispatch`:

1. Python syntax + v1.0.0 instant-command/search/safety/gate smoke tests and unit tests.
2. APK build on `ubuntu-latest` with JDK 17 and the Android SDK. If all four
   repository secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`,
   `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD` are configured, it decodes the
   keystore to an ephemeral runner temp file and builds a signed release APK
   (`assembleRelease`); otherwise it falls back cleanly to the debug APK
   (`assembleDebug`).
3. Uploads artifact `skypilot-v1.0.0-signed-release-apk` or
   `skypilot-v1.0.0-debug-apk`.
4. On `main` / manual runs, publishes the selected
   `skypilot-v1.0.0-*.apk` to the **v1.0.0** GitHub Release for direct public
   download.

## Repository layout

```text
freefall-mobile/
├── .github/workflows/build_apk.yml
├── .env.example            # committed template (no secrets)
├── .gitignore              # ignores .env, build outputs, APKs
├── android_mcp.py          # MCP stdio server v1.0.0 (HTTP transport)
├── brain_bridge.py         # Termux bridge: instant + 3-tier failover
├── tests/test_smoke.py     # Zero-dependency Python smoke tests
├── app/
│   ├── build.gradle
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/freefall/mobile/
│       │   ├── MainActivity.java
│       │   ├── OverlayService.java
│       │   ├── JellyOrbView.java
│       │   ├── PointerOverlay.java
│       │   ├── InkOverlay.java
│       │   ├── GeminiLiveEngine.java
│       │   ├── LiveWebSocketClient.java
│       │   ├── ScreenStreamCapturer.java
│       │   ├── SkyPilotTileService.java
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
│       │   ├── SkyPilotWidgetProvider.java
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
- The Accessibility service is powerful by design; grant it only on devices you
  control and keep the Dry run switch on during testing.

## License

MIT © 2026 Freefall contributors. Patterns inspired by
[walidboulanouar/freefall](https://github.com/walidboulanouar/freefall) (MIT).
