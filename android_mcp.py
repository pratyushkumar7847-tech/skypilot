#!/usr/bin/env python3
"""Freefall-Mobile v0.7.0: Zero-dependency Android Screen-Control MCP Server.

The v0.1 ADB server needed a USB/Wi-Fi debugging bridge. v0.2 talks to the
Freefall-Mobile Android app's own loopback agent on http://127.0.0.1:8765, so
no Wi-Fi, Wireless Debugging, ADB or root is required.

Run as an MCP stdio server (for OpenCode, Antigravity, Claude Desktop, ...):

    python3 ~/freefall-mobile/android_mcp.py

or check connectivity:

    python3 ~/freefall-mobile/android_mcp.py --health
"""
from __future__ import annotations

import argparse
import json
import re
import sys
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any, Dict, List, Optional

VERSION = "0.7.0"
SERVER_INFO = {"name": "freefall-mobile", "version": VERSION}
PROTOCOL_VERSION = "2024-11-05"
DEFAULT_URL = "http://127.0.0.1:8765"
ROOT = Path(__file__).resolve().parent
ENV_PATH = ROOT / ".env"


def read_token_from_env(path: Optional[Path] = None) -> str:
    """Read SKY_PILOT_TOKEN from .env only (never from os.environ)."""
    target = path or ENV_PATH
    try:
        text = target.read_text(encoding="utf-8")
    except OSError:
        return ""
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        if line.startswith("export "):
            line = line[7:].strip()
        if "=" not in line:
            continue
        key, value = line.split("=", 1)
        if key.strip() == "SKY_PILOT_TOKEN":
            value = value.strip()
            if len(value) >= 2 and value[0] == value[-1] and value[0] in ("'", '"'):
                value = value[1:-1]
            return value
    return ""


ACTIONS = (
    "read_screen", "tap_text", "tap_xy", "tap_number", "long_press", "scroll_down",
    "scroll_up", "scroll_until_found", "back", "home", "recents", "notifications",
    "show_numbers", "hide_numbers", "type_text", "press_enter", "submit_search",
    "wait", "open_app", "screenshot", "volume_up", "volume_down", "mute",
    "flashlight_on", "flashlight_off",
)

# Instant-command grammar, shared in spirit with the app's InstantCommands.java.
_POLITE = re.compile(
    r"^(?:please\s+|hey\s+freefall[,\s]+|freefall[,\s]+|can you\s+|could you\s+)+", re.I
)
_PLEASE_SUFFIX = re.compile(r"\s+please[.!]*$", re.I)
_SCROLL_DOWN = re.compile(
    r"^(?:(?:scroll|scrol|skrol)\s+down(?:\s+\d{1,3})?|scroll|niche|neeche|"
    r"स्क्रॉल\s+डाउन|नीचे|swipe\s+up|page\s+down)$",
    re.I,
)
_SCROLL_UP = re.compile(
    r"^(?:(?:scroll|scrol|skrol)\s+up(?:\s+\d{1,3})?|upar|oopar|"
    r"स्क्रॉल\s+अप|ऊपर|swipe\s+down|page\s+up)$",
    re.I,
)
_BACK = re.compile(r"^(?:go\s+)?(?:back|bek|bak|wapas|vapas|बैक|वापस)(?:\s+one\s+page)?$", re.I)
_HOME = re.compile(r"^(?:go\s+(?:to\s+)?)?(?:home|hom|ohm|होम)(?:\s+screen)?$", re.I)
_RECENTS = re.compile(
    r"^(?:(?:open|show|go\s+to)\s+)?(?:recents|recent|recent\s+apps|app\s+switcher|"
    r"रीसेंट|रीसेंट्स)$",
    re.I,
)
_READ = re.compile(
    r"^(?:read(?:\s+(?:the\s+)?screen)?|reed\s+screen|red\s+screen|screen\s+padho|"
    r"रीड\s+स्क्रीन|whats\s+on(?:\s+the\s+)?screen|"
    r"what\s+is\s+on(?:\s+the\s+)?screen|describe(?:\s+the\s+)?screen|"
    r"what\s+can\s+you\s+see)$",
    re.I,
)
_SCROLL_UNTIL_FOUND = re.compile(
    r"^(?:(?:scroll|scrol|skrol)(?:\s+(?:down|up))?\s+(?:until|till|to)\s+"
    r"(?:you\s+)?(?:find|see|reach)\s+(.+?)|"
    r"(?:find|dhoondo|dhundo)\s+(.+?)\s+(?:by\s+)?scroll(?:ing)?|"
    r"(?:scroll|scrol|skrol)\s+(?:karke\s+)?(.+?)\s+(?:dhoondo|dhundo|find\s+karo)|"
    r"(.+?)\s+tak\s+(?:scroll|scrol|skrol)(?:\s+(?:karo|kar\s+do))?)$",
    re.I,
)
_NOTIFICATIONS = re.compile(
    r"^(?:(?:show|open|pull\s+down|view)\s+(?:the\s+)?notifications?|"
    r"notifications?|notification\s+(?:panel|shade|bar|kholo|dikhao)|"
    r"notifications?\s+(?:kholo|dikhao|open\s+karo|show\s+karo)|"
    r"नोटिफिकेशन(?:्स)?(?:\s+(?:खोलो|दिखाओ))?)$",
    re.I,
)
_SHOW_NUMBERS = re.compile(
    r"^(?:(?:show|display)\s+(?:me\s+)?(?:the\s+)?numbers?|"
    r"numbers?\s+(?:dikhao|dikha\s+do|dikha|show\s+karo|show)|"
    r"dikhao\s+numbers?|नंबर(?:्स)?\s+दिखाओ)$",
    re.I,
)
_HIDE_NUMBERS = re.compile(
    r"^(?:(?:hide|clear|remove|dismiss)\s+(?:the\s+)?numbers?|"
    r"numbers?\s+(?:hide\s+karo|hatao|hata\s+do|band\s+karo|chhupao|chhupa\s+do)|"
    r"नंबर(?:्स)?\s+(?:छुपाओ|हटाओ|बंद\s+करो))$",
    re.I,
)
_TAP_NUMBER_PREFIX = re.compile(
    r"^(?:tap|tab|top|tep|dab|tip|cap|click|clik|press|pres|daba|dabao|"
    r"टैप|टैब|क्लिक|दबाओ)\s+(?:number\s+|no\s+|#)?(\d{1,3})$",
    re.I,
)
_TAP_NUMBER_SUFFIX = re.compile(
    r"^(?:number\s+|no\s+|#)?(\d{1,3})\s+(?:dabao|daba|click|tap|press)(?:\s+karo)?$",
    re.I,
)
_VOLUME_UP = re.compile(
    r"^(?:volume\s+(?:up|badhao|badha\s+do|barhao|up\s+karo|increase|tez\s+karo)|"
    r"vol\s+up|(?:sound|aawaz|awaz)\s+(?:badhao|badha\s+do|tez\s+karo|up)|"
    r"louder|वॉल्यूम\s+(?:अप|बढ़ाओ)|आवाज़\s+बढ़ाओ)$",
    re.I,
)
_VOLUME_DOWN = re.compile(
    r"^(?:volume\s+(?:down|kam(?:\s+karo)?|kam\s+kar\s+do|ghatao|down\s+karo|dheere)|"
    r"vol\s+down|(?:sound|aawaz|awaz)\s+(?:kam(?:\s+karo)?|kam\s+kar\s+do|ghatao|down)|"
    r"quieter|वॉल्यूम\s+(?:डाउन|कम\s+करो)|आवाज़\s+कम\s+करो)$",
    re.I,
)
_MUTE = re.compile(
    r"^(?:mute|mute\s+karo|mute\s+kar\s+do|silent|silence|sound\s+off|"
    r"(?:aawaz|awaz)\s+band\s+karo|volume\s+mute|म्यूट(?:\s+करो)?)$",
    re.I,
)
_FLASHLIGHT_ON = re.compile(
    r"^(?:(?:flashlight|flash\s*light|torch|light)\s+"
    r"(?:on|kholo|khol\s+do|chalu\s+karo|chalao|jalao)|"
    r"(?:flashlight|torch)\s+on\s+karo|on\s+(?:the\s+)?(?:flashlight|torch)|"
    r"टॉर्च\s+(?:ऑन|जलाओ|चालू\s+करो)|फ्लैशलाइट\s+(?:ऑन|जलाओ))$",
    re.I,
)
_FLASHLIGHT_OFF = re.compile(
    r"^(?:(?:flashlight|flash\s*light|torch|light)\s+"
    r"(?:off|band\s+karo|band|bujhao|bujha\s+do)|"
    r"(?:flashlight|torch)\s+off\s+karo|off\s+(?:the\s+)?(?:flashlight|torch)|"
    r"टॉर्च\s+(?:ऑफ़|ऑफ|बंद\s+करो|बुझाओ)|फ्लैशलाइट\s+(?:ऑफ़|ऑफ|बंद\s+करो))$",
    re.I,
)
_TAP_WORD = r"(?:tap|tab|top|tep|dab|tip|cap|click|clik|press|pres|daba|dabao|" \
    r"टैप|टैब|क्लिक|दबाओ)"
_TAP_XY = re.compile(r"^" + _TAP_WORD + r"\s+(?:at\s+)?(\d{1,5})\s+(\d{1,5})$", re.I)
_TAP_TEXT = re.compile(r"^" + _TAP_WORD + r"\s+(?:on\s+)?(.+)$", re.I)
_TYPE_TEXT = re.compile(
    r"^(?:start\s+typing|type|taip|tipe|write|likho|likh|टाइप|लिखो)\s+(.+)$", re.I
)
_START_DICTATION = re.compile(
    r"^(?:start\s+typing|type|taip|tipe|write|likho|likh|टाइप|लिखो)$", re.I
)
_STOP_DICTATION = re.compile(
    r"^(?:stop\s+typing|stop\s+dictation|stop\s+mic|mic\s+band(?:\s+karo)?|"
    r"band\s+karo|band\s+kar\s+do|band\s+kar|"
    r"typing\s+band\s+karo|typing\s+band|"
    r"माइक\s+बंद(?:\s+करो)?|टाइपिंग\s+बंद(?:\s+करो)?|बंद\s+करो)$",
    re.I,
)
_SCREENSHOT = re.compile(
    r"^(?:screenshot|screen\s*shot|take\s+(?:a\s+)?screenshot|"
    r"capture\s+(?:the\s+)?screen(?:shot)?|"
    r"screenshot\s+(?:maro|maaro|lo|le\s+lo|lelo|kheencho|khincho|kholo?)|"
    r"screen\s*shot\s+(?:maro|lo)|"
    r"स्क्रीनशॉट(?:\s+(?:मारो|लो|ले\s+लो))?)$",
    re.I,
)
_OPEN_APP_PREFIX = re.compile(r"^(?:open|launch)\s+(?:(?:the\s+)?app\s+)?(.+)$", re.I)
_OPEN_APP_SUFFIX = re.compile(
    r"^(.+?)\s+(?:kholo|khol\s+do|khol|open\s+karo|open\s+kar\s+do|खोलो|खोल\s+दो)$",
    re.I,
)


def _normalize_phrase(text: str) -> str:
    """Case-preserving punctuation/whitespace normalization for ASR aliases."""
    out = text.replace("’", "'").replace("‘", "'")
    out = re.sub(r"['’]", "", out)
    out = re.sub(r"[^\w\s\u0900-\u097F]+", " ", out, flags=re.UNICODE)
    return re.sub(r"\s+", " ", out).strip()


def _prepare_phrase(raw: str) -> str:
    if not raw:
        return ""
    phrase = raw.strip()
    phrase = _POLITE.sub("", phrase).strip()
    phrase = _PLEASE_SUFFIX.sub("", phrase).strip()
    return _normalize_phrase(phrase)


def dictation_start(text: str) -> bool:
    """True when the phrase starts sticky dictation mode (with or without words)."""
    phrase = _prepare_phrase(text)
    if not phrase:
        return False
    return bool(re.match(
        r"^(?:start\s+typing|type|taip|tipe|write|likho|likh|टाइप|लिखो)(?:\s+.+)?$",
        phrase,
        re.I,
    ))


def dictation_stop(text: str) -> bool:
    """True when the phrase ends sticky dictation mode."""
    phrase = _prepare_phrase(text)
    if not phrase:
        return False
    return bool(_STOP_DICTATION.match(phrase))


def instant_parse(raw: str) -> Optional[Dict[str, Any]]:
    """Freefall-style instant command: local grammar, under a millisecond."""
    if not raw:
        return None
    phrase = _prepare_phrase(raw)
    if not phrase:
        return None
    lower = phrase.lower()
    if _SCREENSHOT.match(lower):
        return {"action": "screenshot", "params": {}}
    if _READ.match(lower):
        return {"action": "read_screen", "params": {}}
    if _SCROLL_UNTIL_FOUND.match(phrase):
        m = _SCROLL_UNTIL_FOUND.match(phrase)
        query = None
        if m:
            for group in m.groups():
                if group and group.strip():
                    query = group.strip()
                    break
        if query:
            query = strip_quotes(query)
            if query:
                return {"action": "scroll_until_found", "params": {"text": query}}
    if _SCROLL_DOWN.match(lower):
        return {"action": "scroll_down", "params": {}}
    if _SCROLL_UP.match(lower):
        return {"action": "scroll_up", "params": {}}
    if _BACK.match(lower):
        return {"action": "back", "params": {}}
    if _HOME.match(lower):
        return {"action": "home", "params": {}}
    if _RECENTS.match(lower):
        return {"action": "recents", "params": {}}
    if _NOTIFICATIONS.match(lower):
        return {"action": "notifications", "params": {}}
    if _SHOW_NUMBERS.match(lower):
        return {"action": "show_numbers", "params": {}}
    if _HIDE_NUMBERS.match(lower):
        return {"action": "hide_numbers", "params": {}}
    if _VOLUME_UP.match(lower):
        return {"action": "volume_up", "params": {}}
    if _VOLUME_DOWN.match(lower):
        return {"action": "volume_down", "params": {}}
    if _MUTE.match(lower):
        return {"action": "mute", "params": {}}
    if _FLASHLIGHT_ON.match(lower):
        return {"action": "flashlight_on", "params": {}}
    if _FLASHLIGHT_OFF.match(lower):
        return {"action": "flashlight_off", "params": {}}
    if _STOP_DICTATION.match(lower):
        return {"action": "stop_dictation", "params": {}}
    if _START_DICTATION.match(lower):
        return {"action": "start_dictation", "params": {}}
    m = _OPEN_APP_PREFIX.match(phrase)
    if m:
        app = strip_quotes(m.group(1).strip())
        if app:
            return {"action": "open_app", "params": {"app": app}}
    m = _OPEN_APP_SUFFIX.match(phrase)
    if m:
        app = strip_quotes(m.group(1).strip())
        if app:
            return {"action": "open_app", "params": {"app": app}}
    m = _TAP_XY.match(phrase)
    if m:
        return {"action": "tap_xy", "params": {"x": int(m.group(1)), "y": int(m.group(2))}}
    m = _TAP_NUMBER_PREFIX.match(phrase) or _TAP_NUMBER_SUFFIX.match(phrase)
    if m:
        number = int(m.group(1))
        if number > 0:
            return {"action": "tap_number", "params": {"number": number}}
    m = _TYPE_TEXT.match(phrase)
    if m:
        text = strip_quotes(m.group(1).strip())
        if text:
            return {"action": "type_text", "params": {"text": text}}
        return None
    m = _TAP_TEXT.match(phrase)
    if m:
        label = strip_quotes(m.group(1).strip())
        if label:
            return {"action": "tap_text", "params": {"text": label}}
    return None


def strip_quotes(text: str) -> str:
    if len(text) >= 2 and text[0] == text[-1] and text[0] in ("'", '"'):
        return text[1:-1].strip()
    return text


# --------------------------------------------------------------------- agent


class AgentError(RuntimeError):
    pass


def http_json(base_url: str, method: str, path: str, body: Optional[Dict[str, Any]] = None,
              timeout: float = 8.0, token: str = "") -> Dict[str, Any]:
    url = base_url.rstrip("/") + path
    data = None
    headers = {"Accept": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        headers["Content-Type"] = "application/json; charset=utf-8"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            status = resp.status
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8", errors="replace")
        status = exc.code
    except (urllib.error.URLError, OSError) as exc:
        reason = getattr(exc, "reason", exc)
        return {
            "ok": False,
            "offline": True,
            "error": (
                f"Cannot reach Freefall-Mobile at {base_url} ({reason}). "
                "Enable the app's Accessibility service 'Freefall Screen Agent' and keep the app installed."
            ),
        }
    try:
        out = json.loads(raw) if raw.strip() else {}
    except json.JSONDecodeError:
        out = {"ok": False, "error": f"non-JSON response (HTTP {status})", "body": raw[:300]}
    if not isinstance(out, dict):
        out = {"ok": False, "error": "unexpected response shape", "body": raw[:300]}
    if status >= 400 and "ok" not in out:
        out["ok"] = False
    return out


def agent_health(base_url: str, token: str = "") -> Dict[str, Any]:
    return http_json(base_url, "GET", "/health", timeout=4.0, token=token)


def agent_screen(base_url: str, token: str = "") -> Dict[str, Any]:
    return http_json(base_url, "GET", "/screen", timeout=8.0, token=token)


def agent_command(base_url: str, action: str, *, dry_run: bool = True, confirm: bool = False,
                  params: Optional[Dict[str, Any]] = None, token: str = "") -> Dict[str, Any]:
    body: Dict[str, Any] = {"action": action, "dry_run": bool(dry_run), "confirm": bool(confirm)}
    for k, v in (params or {}).items():
        if k not in ("action", "dry_run", "confirm"):
            body[k] = v
    return http_json(base_url, "POST", "/command", body, token=token)


def _schema(props: Optional[Dict[str, Any]] = None, required: Optional[List[str]] = None) -> Dict[str, Any]:
    return {
        "type": "object",
        "properties": props or {},
        "required": required or [],
        "additionalProperties": False,
    }


_DRY = {
    "dry_run": {"type": "boolean", "default": True,
                "description": "Report what would happen without touching the screen (default true)."},
    "confirm": {"type": "boolean", "default": False,
                "description": "Explicitly confirm a risky action flagged by the safety gate."},
}

TOOLS: List[Dict[str, Any]] = [
    {"name": "phone_health", "description": "Check whether the local Freefall-Mobile agent is reachable on 127.0.0.1:8765.",
     "inputSchema": _schema()},
    {"name": "read_screen", "description": "Read visible screen elements (text, descriptions, buttons, tap centers, bounds).",
     "inputSchema": _schema({"dry_run": _DRY["dry_run"]})},
    {"name": "screenshot", "description": "Take a screenshot using Android AccessibilityService GLOBAL_ACTION_TAKE_SCREENSHOT (Android 9+).",
     "inputSchema": _schema({"dry_run": _DRY["dry_run"]})},
    {"name": "tap_text", "description": "Tap the visible element whose text or description matches. Safety gate asks before risky taps.",
     "inputSchema": _schema({"text": {"type": "string"}, **_DRY}, ["text"])},
    {"name": "tap_xy", "description": "Tap screen pixel (x, y). Safety gate asks for risky targets when known.",
     "inputSchema": _schema({"x": {"type": "integer"}, "y": {"type": "integer"}, **_DRY}, ["x", "y"])},
    {"name": "long_press", "description": "Long-press screen pixel (x, y) for 450-2000ms.",
     "inputSchema": _schema({"x": {"type": "integer"}, "y": {"type": "integer"},
                             "duration_ms": {"type": "integer", "default": 700}, **_DRY}, ["x", "y"])},
    {"name": "scroll_down", "description": "Scroll the screen down (swipe up).", "inputSchema": _schema({"dry_run": _DRY["dry_run"]})},
    {"name": "scroll_up", "description": "Scroll the screen up (swipe down).", "inputSchema": _schema({"dry_run": _DRY["dry_run"]})},
    {"name": "back", "description": "Press Android Back.", "inputSchema": _schema({"dry_run": _DRY["dry_run"]})},
    {"name": "home", "description": "Go to the Android home screen.", "inputSchema": _schema({"dry_run": _DRY["dry_run"]})},
    {"name": "recents", "description": "Open the recent-apps overview.", "inputSchema": _schema({"dry_run": _DRY["dry_run"]})},
    {"name": "type_text", "description": "Type text into the focused/editable field (appends at cursor). Safety gate asks for risky text.",
     "inputSchema": _schema({"text": {"type": "string"}, **_DRY}, ["text"])},
    {"name": "press_enter", "description": "Press keyboard Enter/Search on the focused field or click a visible Search/Go button.",
     "inputSchema": _schema({"dry_run": _DRY["dry_run"], "confirm": _DRY["confirm"]})},
    {"name": "submit_search", "description": "Submit a search field via IME Search/Enter or visible Search/Go button.",
     "inputSchema": _schema({"dry_run": _DRY["dry_run"], "confirm": _DRY["confirm"]})},
    {"name": "wait", "description": "Wait for loading/animation settle time (ms clamped 500..4000).",
     "inputSchema": _schema({"ms": {"type": "integer", "default": 1000},
                             "dry_run": _DRY["dry_run"]})},
    {"name": "open_app", "description": "Launch an installed app by name (case-insensitive fuzzy match, e.g. 'open Chrome').",
     "inputSchema": _schema({"app": {"type": "string"}, "dry_run": _DRY["dry_run"]}, ["app"])},
    {"name": "instant_cmd", "description": "Freefall-style instant command (e.g. 'scroll down', 'tap Settings', 'back', 'read screen').",
     "inputSchema": _schema({"phrase": {"type": "string"}, "dry_run": _DRY["dry_run"], "confirm": _DRY["confirm"]}, ["phrase"])},
    {"name": "decide", "description": "Fast local planner: maps an instant phrase to one phone action, or reports that the request needs a model.",
     "inputSchema": _schema({"text": {"type": "string"}}, ["text"])},
]


def call_tool(base_url: str, name: str, args: Dict[str, Any], token: str = "") -> Dict[str, Any]:
    dry = bool(args.get("dry_run", True))
    confirm = bool(args.get("confirm", False))
    if name == "phone_health":
        return agent_health(base_url, token=token)
    if name == "read_screen":
        return agent_screen(base_url, token=token)
    if name == "screenshot":
        return agent_command(base_url, "screenshot", dry_run=dry, confirm=confirm, token=token)
    if name == "tap_text":
        return agent_command(base_url, "tap_text", dry_run=dry, confirm=confirm,
                             params={"text": str(args.get("text", ""))}, token=token)
    if name == "tap_xy":
        return agent_command(base_url, "tap_xy", dry_run=dry, confirm=confirm,
                             params={"x": int(args.get("x", 0)), "y": int(args.get("y", 0))},
                             token=token)
    if name == "long_press":
        return agent_command(base_url, "long_press", dry_run=dry, confirm=confirm,
                             params={"x": int(args.get("x", 0)), "y": int(args.get("y", 0)),
                                     "duration_ms": int(args.get("duration_ms", 700))},
                             token=token)
    if name in ("press_enter", "submit_search"):
        return agent_command(base_url, name, dry_run=dry, confirm=confirm, token=token)
    if name == "wait":
        ms = max(500, min(4000, int(args.get("ms", 1000))))
        return agent_command(base_url, "wait", dry_run=bool(args.get("dry_run", False)),
                             confirm=confirm, params={"ms": ms}, token=token)
    if name in ("scroll_down", "scroll_up", "back", "home", "recents"):
        return agent_command(base_url, name, dry_run=dry, confirm=confirm, token=token)
    if name == "type_text":
        return agent_command(base_url, "type_text", dry_run=dry, confirm=confirm,
                             params={"text": str(args.get("text", ""))}, token=token)
    if name == "open_app":
        app = str(args.get("app", args.get("text", "")))
        return agent_command(base_url, "open_app", dry_run=dry, confirm=confirm,
                             params={"app": app}, token=token)
    if name == "instant_cmd":
        phrase = str(args.get("phrase", ""))
        parsed = instant_parse(phrase)
        if parsed is None:
            return {"ok": False, "error": f"not an instant command: {phrase!r}",
                    "hint": "Use a model or decide for natural language."}
        if parsed["action"] in ("start_dictation", "stop_dictation"):
            return {"ok": True, **parsed, "tier": "local-planner"}
        return agent_command(base_url, parsed["action"], dry_run=dry, confirm=confirm,
                             params=parsed["params"], token=token)
    if name == "decide":
        text = str(args.get("text", ""))
        parsed = instant_parse(text)
        if parsed is None:
            return {"ok": False, "needs_brain": True,
                    "error": "not an instant command; this needs a language model"}
        out = dict(parsed)
        out["ok"] = True
        out["tier"] = "local-planner"
        return out
    return {"ok": False, "error": f"Unknown tool: {name}"}


# ------------------------------------------------------------------ MCP loop


def _write(msg: Dict[str, Any]) -> None:
    sys.stdout.write(json.dumps(msg) + "\n")
    sys.stdout.flush()


def _handle(base_url: str, req: Dict[str, Any], token: str = "") -> Optional[Dict[str, Any]]:
    mid = req.get("id")
    method = req.get("method", "")
    params = req.get("params") or {}
    if mid is None:
        return None  # notification
    if method == "initialize":
        result: Any = {
            "protocolVersion": PROTOCOL_VERSION,
            "capabilities": {"tools": {}},
            "serverInfo": SERVER_INFO,
        }
    elif method == "ping":
        result = {}
    elif method == "tools/list":
        result = {"tools": TOOLS}
    elif method == "tools/call":
        name = params.get("name", "")
        arguments = params.get("arguments") or {}
        try:
            out = call_tool(base_url, name, arguments, token=token)
        except Exception as exc:  # never crash the MCP loop on a bad argument
            out = {"ok": False, "error": f"{type(exc).__name__}: {exc}"}
        is_error = not bool(out.get("ok", False))
        result = {
            "content": [{"type": "text", "text": json.dumps(out, indent=2, ensure_ascii=False)}],
            "isError": is_error,
        }
    else:
        return {"jsonrpc": "2.0", "id": mid,
                "error": {"code": -32601, "message": f"Method not found: {method}"}}
    return {"jsonrpc": "2.0", "id": mid, "result": result}


def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Freefall-Mobile v0.7.0 MCP server (loopback HTTP transport)")
    parser.add_argument("--url", default=DEFAULT_URL, help="agent base URL (default %(default)s)")
    parser.add_argument("--token", default=None,
                        help="bearer token (default: SKY_PILOT_TOKEN from .env)")
    parser.add_argument("--health", action="store_true", help="print agent health and exit")
    parser.add_argument("--version", action="store_true", help="print version and exit")
    args = parser.parse_args(argv)
    if args.version:
        print(f"freefall-mobile {VERSION}")
        return 0
    token = args.token if args.token is not None else read_token_from_env()
    if args.health:
        out = agent_health(args.url, token=token)
        print(json.dumps(out, indent=2))
        return 0 if out.get("ok") else 1

    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            req = json.loads(line)
        except json.JSONDecodeError:
            continue
        if not isinstance(req, dict):
            continue
        resp = _handle(args.url, req, token=token)
        if resp is not None:
            _write(resp)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
