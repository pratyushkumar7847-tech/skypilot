# SkyPilot v0.5.0

A plain-Java Android screen-control agent with a floating microphone bubble and a
Termux "brain bridge" — **no Wi-Fi, no ADB, no Wireless Debugging and no root
required**. Everything between the bridge and the phone runs over the device's
own loopback interface (`127.0.0.1`).

Built as a lean follow-up to [Freefall](https://github.com/walidboulanouar/freefall)
and the v0.1 ADB-only MCP server.

**v0.5.0 additions:** smart dual-mode Gemini brain (`gemini-3.5-flash-lite`) that answers
questions in natural Hindi/Hinglish spoken `reply` and still controls the phone, optional
resized JPEG screenshot vision attachment via `AccessibilityService.takeScreenshot` (Android
11+, no MediaProjection popup, no root), spoken replies via Gemini TTS
(`gemini-2.5-flash-preview-tts`, voice Aoede, 24kHz PCM through AudioTrack) with instant
Android TextToSpeech hi-IN/en-IN fallback, dismissible translucent reply bubble, and auto-hide
edge peek: after 5s IDLE the orb tucks into a 12dp 35%-alpha edge tab that slides the full orb
back out and starts listening when tapped.

---

## What is in v0.5.0

| Piece | File | Purpose |
| --- | --- | --- |
| Floating jelly orb + mic | `app/src/main/java/com/freefall/mobile/OverlayService.java` | Draggable 84dp jelly orb overlay that docks to a screen edge, auto-hides into a slim translucent edge tab after 5s IDLE, and listens when tapped (on-device `SpeechRecognizer`). Tap once for continuous hands-free listening, tap again to stop. |
| Morphing orb mascot | `app/src/main/java/com/freefall/mobile/JellyOrbView.java` | Zero-dependency Canvas mascot with 7 live states: IDLE, LISTENING, READ_SCREEN, THINKING, DONE, SAFETY_ALERT, ERROR. |
| Screen agent | `app/src/main/java/com/freefall/mobile/ScreenAgentService.java` | `AccessibilityService` exposing actions on **http://127.0.0.1:8765** plus on-demand `takeScreenshot` JPEG capture on Android 11+. |
| Spoken replies | `app/src/main/java/com/freefall/mobile/VoiceSpeaker.java` | Gemini TTS (`gemini-2.5-flash-preview-tts`, Aoede, Key 1 -> Key 2 failover, 24kHz 16-bit mono PCM via AudioTrack) with instant built-in TextToSpeech `hi-IN` / `en-IN` fallback. |
| Safety gate | `app/src/main/java/com/freefall/mobile/SafetyGate.java` | Forces explicit confirmation before risky actions; dry-run never touches the screen. |
| Instant commands | `app/src/main/java/com/freefall/mobile/InstantCommands.java` | Freefall-style local English + Indian-English/Hinglish grammar resolved in under 1 ms. |
| Encrypted key vault | `app/src/main/java/com/freefall/mobile/SecureVault.java` | Android Keystore AES/GCM/NoPadding storage for Gemini keys, with optional PBKDF2-HMAC-SHA256 + salt PIN lock. |
| Direct Gemini fallback | `app/src/main/java/com/freefall/mobile/GeminiClient.java` | Dual-mode HTTPS Gemini brain (`gemini-3.5-flash-lite`) with question `reply` mode, optional screenshot `inline_data`, code-fence stripping and plain-text reply fallback, Key 1 -> Key 2 failover. |
| Setup screen | `app/src/main/java/com/freefall/mobile/MainActivity.java` | Permission buttons, bubble start/stop, dry-run switch, agent health check, and appended API Keys & Continuous Mic section (with voice replies toggle). |
| MCP server | `android_mcp.py` | Zero-dependency MCP stdio server exposing the phone actions (HTTP transport, replaces the v0.1 ADB server). |
| Termux brain bridge | `brain_bridge.py` | Instant commands + 3-tier failover (primary MCP -> `GEMINI_API_KEY_1` -> `GEMINI_API_KEY_2` on 429/quota). |
| CI | `.github/workflows/build_apk.yml` | Builds `app-debug.apk` on GitHub Actions and publishes it to the `v0.5.0` Release. |

## Quick start

### 1. Install the APK

Download `freefall-mobile-v0.5.0-debug.apk` from the repository's
**Releases** page (or from the **Actions** run artifacts). Open it on the phone
and allow "Install unknown apps" for your browser/file manager.

### 2. Grant permissions inside the app

Open **SkyPilot** and use the buttons on the setup screen:

1. **Overlay permission** — *Display over other apps*.
2. **Microphone + notifications** — runtime permission dialog.
3. **Accessibility** — Settings -> Accessibility -> Installed apps ->
   **SkyPilot Screen Agent** -> On. This starts the loopback agent on
   `127.0.0.1:8765`.
4. **Start floating bubble** — the living jelly orb appears on the screen edge. Tap **Preview Orb States** in the app (or long-press the orb) to cycle all 7 morphing reactions without an API key.

Tap **Check local agent** in the app; it should report
`Agent online on 127.0.0.1:8765`.

### 3. Use it

- Tap the docked bubble and speak an instant command:
  `scroll down`, `scroll up`, `back`, `home`, `recents`, `read screen`,
  `tap Settings`, `tap 540 1200`, `type hello world`.
- Indian-English/Hinglish aliases are recognized too: `tab Settings`,
  `top Subscribe`, `niche`, `upar`, `wapas`, `likho hello`, etc.
- Continuous hands-free mode is ON by default (`Keep mic listening until tapped
  again` in Section 5): tap the orb once to start, tap again to stop. It uses
  `en-IN` recognition with 5 candidates and restarts after a 400 ms backoff.
- Non-instant commands go to the Termux brain bridge; if the bridge is not
  reachable and keys are saved in the encrypted vault, `GeminiClient` calls
  Gemini directly (Key 1 -> Key 2 failover on 429/quota) and still goes through
  the local SafetyGate confirmation flow.
- Questions and chat ("ye kya hai", "batao", "explain", screen questions) get a
  natural Hindi/Hinglish `reply` that is shown in a dismissible translucent
  bubble (~6 seconds) and spoken aloud with Gemini TTS (or Android TTS fallback).
  The mic pauses while speaking and resumes continuous listening afterwards.
- Screen questions also attach a resized JPEG screenshot (max 720px wide,
  quality 70) captured with Android 11+ `AccessibilityService.takeScreenshot`,
  with text-only fallback on older Android versions.
- After 5 seconds of IDLE (not listening/speaking), the orb smoothly tucks into
  a slim 12dp translucent edge tab; tapping the tab slides the orb back out and
  starts listening. Turn spoken replies off any time with the Section 5 toggle.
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
  screen actions: read_screen, tap_text, tap_xy,
                  scroll_down, scroll_up, back, home, recents, type_text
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
| `GET` | `/health` | Open status check: `{"ok":true,"version":"0.5.0","accessibility":true,"dry_run":false}` |
| `GET` | `/screen` | Bearer token required. Same as `read_screen`: visible labels, bounds, centers, clickable/editable flags. |
| `GET` | `/voice?since=<ts>` | Bearer token required. Poll the last queued non-instant voice transcript. |
| `POST` | `/command` | Bearer token required. Run an action (JSON body). |
| `POST` | `/voice` | Bearer token required. Submit recognized speech; instant commands run immediately, others queue. |

### Actions

| Action | Parameters | Notes |
| --- | --- | --- |
| `read_screen` | none | Visible elements from the active window. |
| `tap_text` | `text` | Matches text or content-description (exact first, then substring); clicks the clickable ancestor, otherwise taps its center. |
| `tap_xy` | `x`, `y` | Accessibility gesture at pixel coordinates. |
| `scroll_down` / `scroll_up` | none | `ACTION_SCROLL_FORWARD/BACKWARD` on a scrollable node, falling back to a swipe gesture. |
| `back` / `home` / `recents` | none | Global accessibility actions. |
| `type_text` | `text` | `ACTION_SET_TEXT` on the focused/editable field. |

Common flags: `dry_run` (boolean; default from the app's Dry run switch) and
`confirm` (boolean; required for risky actions).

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
  sends the command with `confirm: true`.
- **CLI confirmation**: `brain_bridge.py` asks `[y/N]` on the terminal before
  sending risky actions (override only with `--yes`).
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
# FREEFALL_DEVICE_URL=http://127.0.0.1:8765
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

Zero-dependency MCP stdio server (v0.5.0, HTTP transport to the app):

```bash
python3 ~/freefall-mobile/android_mcp.py            # MCP stdio server
python3 ~/freefall-mobile/android_mcp.py --health   # connectivity check
```

Tools: `phone_health`, `read_screen`, `tap_text`, `tap_xy`, `scroll_down`,
`scroll_up`, `back`, `home`, `recents`, `type_text`, `instant_cmd`, `decide`.
Mutation tools default to `dry_run: true` and require `confirm: true` for risky
targets (enforced again by the app). Point OpenCode/Antigravity or any MCP
client at the command above.

## Building locally

Requirements: JDK 17 and Android SDK platform 34 (compileSdk 34, minSdk 26).

```bash
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

The app has **no third-party Gradle dependencies** (plain `android.*` APIs),
so builds are small and fast.

## CI / APK download

`.github/workflows/build_apk.yml` runs on pushes to `main`, pull requests and
`workflow_dispatch`:

1. Python syntax + instant-command/safety smoke test.
2. Debug APK build on `ubuntu-latest` with JDK 17 and the Android SDK.
3. Uploads artifact `freefall-mobile-v0.5.0-debug-apk`.
4. On `main` / manual runs, publishes `freefall-mobile-v0.5.0-debug.apk` to the
   **v0.5.0** GitHub Release for direct public download.

## Repository layout

```text
freefall-mobile/
├── .github/workflows/build_apk.yml
├── .env.example            # committed template (no secrets)
├── .gitignore              # ignores .env, build outputs, APKs
├── android_mcp.py          # MCP stdio server v0.5.0 (HTTP transport)
├── brain_bridge.py         # Termux bridge: instant + 3-tier failover
├── tests/test_smoke.py     # Zero-dependency Python smoke tests
├── app/
│   ├── build.gradle
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/freefall/mobile/
│       │   ├── MainActivity.java
│       │   ├── OverlayService.java
│       │   ├── ScreenAgentService.java
│       │   ├── SafetyGate.java
│       │   ├── InstantCommands.java
│       │   ├── GeminiClient.java
│       │   ├── VoiceSpeaker.java
│       │   ├── SecureVault.java
│       │   ├── AgentClient.java
│       │   └── Prefs.java
│       └── res/            # strings, icons, accessibility config
├── build.gradle / settings.gradle / gradle.properties
├── gradle/wrapper/ + gradlew + gradlew.bat
└── LICENSE (MIT)
```

## Security notes

- The agent endpoint listens only on `127.0.0.1:8765`, never on Wi-Fi or
  cellular interfaces.
- Debug APK is debug-signed; install it only on your own device.
- `.env` is ignored by git; rotate any key pasted elsewhere.
- The Accessibility service is powerful by design; grant it only on devices you
  control and keep the Dry run switch on during testing.

## License

MIT © 2026 Freefall contributors. Patterns inspired by
[walidboulanouar/freefall](https://github.com/walidboulanouar/freefall) (MIT).
