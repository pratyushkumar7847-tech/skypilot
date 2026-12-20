#!/usr/bin/env python3
"""Stardive v1.3.0: Zero-dependency Android Screen-Control MCP Server.

The v0.1 ADB server needed a USB/Wi-Fi debugging bridge. v0.2 talks to the
Stardive Android app's own loopback agent on http://127.0.0.1:8765, so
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

VERSION = "1.7.0"
SERVER_INFO = {"name": "stardive", "version": VERSION}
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
    "read_screen", "tap_text", "tap_xy", "tap_id", "tap_number", "human_tap", "human_swipe",
    "long_press", "swipe", "scroll", "scroll_down",
    "scroll_up", "scroll_until_found", "back", "home", "recents", "notifications",
    "show_numbers", "hide_numbers", "type_text", "press_enter", "submit_search",
    "wait", "open_app", "screenshot", "volume_up", "volume_down", "mute",
    "flashlight_on", "flashlight_off", "update_plan", "zoom_region",
    "open_deep_link", "hand_to_user",
    "open_adfree_browser", "extract_web_elements", "click_web_id", "type_web_id",
)
MAX_PLAN_STEPS = 30
MAX_AGENT_STEPS = 30
LOCAL_VOICE_ACTIONS = (
    "start_dictation", "stop_dictation", "define_macro", "run_macro",
    "delete_macro", "study_note", "study_mode_on", "study_mode_off",
    "set_gesture_mode", "set_live_mode",
    "set_quick_write", "set_coach_mode",
)

# Instant-command grammar, shared in spirit with the app's InstantCommands.java.
_POLITE = re.compile(
    r"^(?:please\s+|hey\s+(?:stardive|skypilot|freefall)[,\s]+|(?:stardive|skypilot|freefall)[,\s]+|can you\s+|could you\s+)+", re.I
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
_MACRO_DEF_PATTERNS = (
    re.compile(
        r"^(?:save|learn|set|add)\s+macro\s+(?:named\s+)?([\w -]{1,40}?)\s*(?::|=|for|to|ke\s+liye)\s*(.+)$",
        re.I,
    ),
    re.compile(
        r"^(?:naya\s+)?macro\s+(?:banao|save\s+karo|bana\s+do|bana)\s+([\w -]{1,40}?)\s*(?::|=|\s+(?:ke\s+liye|for|to)\s+|\s+)(.+)$",
        re.I,
    ),
    re.compile(r"^(?:save|learn|set|add)\s+macro\s+([\w -]{1,40}?)\s+(.+)$", re.I),
)
_MACRO_RUN_PREFIX = re.compile(r"^(?:run|play|start)\s+macro\s+(.+)$", re.I)
_MACRO_RUN_SUFFIX = re.compile(
    r"^macro\s+(.+?)\s+(?:chalao|chala\s+do|run\s+karo|run\s+kar\s+do|karo)$", re.I
)
_MACRO_RUN_BARE = re.compile(r"^macro\s+(.+)$", re.I)
_MACRO_DELETE = re.compile(
    r"^(?:delete|remove|forget)\s+macro\s+(.+)$|^macro\s+(.+?)\s+(?:hatao|hata\s+do|delete|remove|mita\s+do)$",
    re.I,
)
_STUDY_MODE_ON = re.compile(
    r"^(?:study\s+mode|padhai\s+mode|study)\s+(?:on|chalu|chalu\s+karo|start|shuru)(?:\s+karo)?$", re.I
)
_STUDY_MODE_OFF = re.compile(
    r"^(?:study\s+mode|padhai\s+mode|study)\s+(?:off|band|band\s+karo|stop)(?:\s+karo)?$", re.I
)
_STUDY_NOTE = re.compile(
    r"^(?:study\s+note|note|likho\s+note|yaad\s+rakho|remember|note\s+(?:karo|likho|save\s+karo))\s*[:\-]?\s*(.+)$",
    re.I,
)
_DEEP_LINK = re.compile(
    r"^(?:(?:open|kholo|khol\s+do|launch|go\s+to)\s+)?(?:deep\s*link|deeplink|link|url)\s*[:\-]?\s*(\S+)$",
    re.I,
)
_HAND_TO_USER = re.compile(
    r"^(?:hand\s*(?:it\s*)?(?:over|off)?\s*to\s*(?:the\s*)?user|mujhe\s+de\s+do|"
    r"main\s+(?:khud|kar\s+lunga|karunga)|user\s+ko\s+do|pause\s+karo)$",
    re.I,
)
# v1.2.0 human gesture modes + Gemini Live voice mode toggles.
_GESTURE_STRAIGHT = re.compile(
    r"^(?:(?:set|use|switch(?:\s+to)?|change(?:\s+to)?|enable|turn\s+on)\s+)?"
    r"(?:(?:gesture|swipe)\s+mode\s+)?(?:gesture\s+)?"
    r"(?:straight|seedha|direct|line)"
    r"(?:\s+(?:gesture\s+)?(?:mode|gesture|swipe))*"
    r"(?:\s+(?:karo|kar\s+do|on|chalu\s+karo))?$",
    re.I,
)
_GESTURE_HUMAN_CURVE = re.compile(
    r"^(?:(?:set|use|switch(?:\s+to)?|change(?:\s+to)?|enable|turn\s+on)\s+)?"
    r"(?:(?:gesture|swipe)\s+mode\s+)?(?:gesture\s+)?"
    r"(?:human\s*curve|human\s+gesture|human|curve|natural|windmouse)"
    r"(?:\s+(?:gesture\s+)?(?:mode|gesture|swipe))*"
    r"(?:\s+(?:karo|kar\s+do|on|chalu\s+karo))?$",
    re.I,
)
_GESTURE_ORBIT_ARC = re.compile(
    r"^(?:(?:set|use|switch(?:\s+to)?|change(?:\s+to)?|enable|turn\s+on)\s+)?"
    r"(?:(?:gesture|swipe)\s+mode\s+)?(?:gesture\s+)?"
    r"(?:orbit\s*arc|orbit|arc|curved|joystick)"
    r"(?:\s+(?:gesture\s+)?(?:mode|gesture|swipe))*"
    r"(?:\s+(?:karo|kar\s+do|on|chalu\s+karo))?$",
    re.I,
)
_LIVE_WORDS = r"(?:live|realtime|real\s+time|gemini\s+live)(?:\s+(?:voice|audio))?(?:\s+mode)?"
_LIVE_VOICE_ON = re.compile(
    r"^(?:(?:turn\s+on|start|enable)\s+(?:the\s+)?" + _LIVE_WORDS + r"(?:\s+karo)?|"
    + _LIVE_WORDS + r"\s+(?:on|enable|chalu(?:\s+karo)?|start(?:\s+karo)?))$",
    re.I,
)
_LIVE_VOICE_OFF = re.compile(
    r"^(?:(?:turn\s+off|stop|disable)\s+(?:the\s+)?" + _LIVE_WORDS + r"(?:\s+karo)?|"
    + _LIVE_WORDS + r"\s+(?:off|disable|band(?:\s+karo)?|stop(?:\s+karo)?))$",
    re.I,
)
_QUICK_WRITE_WORDS = r"(?:quick\s*write|quickwrite|quick\s+likho)(?:\s+mode)?"
_QUICK_WRITE_ON = re.compile(
    r"^(?:(?:turn\s+on|enable|start)\s+(?:the\s+)?" + _QUICK_WRITE_WORDS + r"(?:\s+karo)?|"
    + _QUICK_WRITE_WORDS + r"\s+(?:on|enable|chalu(?:\s+karo)?|start(?:\s+karo)?))$",
    re.I,
)
_QUICK_WRITE_OFF = re.compile(
    r"^(?:(?:turn\s+off|disable|stop)\s+(?:the\s+)?" + _QUICK_WRITE_WORDS + r"(?:\s+karo)?|"
    + _QUICK_WRITE_WORDS + r"\s+(?:off|disable|band(?:\s+karo)?|stop(?:\s+karo)?))$",
    re.I,
)
_COACH_WORDS = r"(?:(?:live\s+|voice\s+)?coach(?:\s+mode)?)"
_COACH_MODE_ON = re.compile(
    r"^(?:(?:turn\s+on|enable|start)\s+(?:the\s+)?" + _COACH_WORDS + r"(?:\s+karo)?|"
    + _COACH_WORDS + r"\s+(?:on|enable|chalu(?:\s+karo)?|start(?:\s+karo)?))$",
    re.I,
)
_COACH_MODE_OFF = re.compile(
    r"^(?:(?:turn\s+off|disable|stop)\s+(?:the\s+)?" + _COACH_WORDS + r"(?:\s+karo)?|"
    + _COACH_WORDS + r"\s+(?:off|disable|band(?:\s+karo)?|stop(?:\s+karo)?))$",
    re.I,
)
_PLATFORM = (
    r"(?:youtube|yt|google|chrome|browser|amazon|flipkart|spotify|instagram|"
    r"facebook|twitter|whatsapp|play\s*store|maps|zomato|swiggy|netflix|linkedin|reddit|songs?|videos?)"
)
_LOC = r"(?:mein|me|par|pe|per|on|andar|inside|in)"
_GO = r"(?:jaakar|jaa\s*kar|jaake|ja\s*kar|jake|ja)"
_FILLER = (
    r"(?:karo|kar\s*do|kar\s*de|kar|kijiye|karke|dikhao|dikha\s*do|dikha|"
    r"kholo|khol\s*do|khol|chalao|chala\s*do|play\s*karo|play|dekhao|dekhna|batao|bata\s*do|please|zara|thoda)"
)
_SEARCH_PREFIXES = (
    re.compile(r"^" + _PLATFORM + r"\s+" + _LOC + r"\s+" + _GO + r"\s+", re.I),
    re.compile(r"^" + _PLATFORM + r"\s+" + _LOC + r"\s+", re.I),
    re.compile(r"^(?:on|in|via|using)\s+" + _PLATFORM + r"\s+", re.I),
    re.compile(r"^(?:" + _GO + r"|open\s+karke|khol\s+karke|kholke)\s+", re.I),
    re.compile(r"^(?:kholo|khol\s*do|khol|open(?:\s+up)?)\s+", re.I),
    re.compile(r"^" + _PLATFORM + r"\s+", re.I),
    re.compile(
        r"^(?:jara\s+|zara\s+)?(?:search(?:\s+for)?|dhundo|dhondo|khojo|khoj|find|lookup|look\s*up)"
        r"(?:\s+(?:karo|kar\s*do|kar\s*de|kar|kijiye|karke|for|on|in|par|pe|mein|me))*\s+",
        re.I,
    ),
)
_SEARCH_SUFFIXES = (
    re.compile(r"\s+" + _LOC + r"\s+" + _PLATFORM + r"\s*$", re.I),
    re.compile(r"\s+(?:" + _LOC + r"|on|in|via|using)\s+" + _PLATFORM + r"\s*$", re.I),
    re.compile(r"\s+(?:search|dhundo|dhondo|khojo|khoj|find|lookup|look\s*up)"
               r"(?:\s+" + _FILLER + r")*\s*$", re.I),
    re.compile(r"\s+" + _FILLER + r"\s*$", re.I),
    re.compile(r"\s+please[.!]*\s*$", re.I),
    re.compile(r"\s+" + _PLATFORM + r"\s*$", re.I),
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


def clean_search_query(raw: str) -> str:
    """Clean Search Query Extractor Rule (v1.1.0).

    Strips wrappers/fillers like "YouTube mein jaakar search karo",
    "dikhao", "kholo" so type_text types only clean search keywords.
    """
    if not raw:
        return ""
    original = strip_quotes(raw.strip())
    if not original:
        return ""
    text = original
    changed = False
    for _ in range(12):
        previous = text
        for pattern in _SEARCH_PREFIXES:
            updated = pattern.sub("", text, count=1).strip()
            if updated != text:
                changed = True
                text = updated
        for pattern in _SEARCH_SUFFIXES:
            updated = pattern.sub("", text, count=1).strip()
            if updated != text:
                changed = True
                text = updated
        if text == previous or not text:
            break
    text = re.sub(r"\s+", " ", text).strip()
    text = re.sub(r"^[\-:,.\s]+|[\-:,.\s]+$", "", text).strip()
    if not text:
        return strip_quotes(original)
    return text if changed else strip_quotes(original)


def extract_search_query(raw: str) -> str:
    """Alias for clean_search_query (clean keywords only)."""
    return clean_search_query(raw)


_BLOCKED_URI_SCHEMES = ("file:", "javascript:", "content:", "data:", "vbscript:")


def _is_deep_link_uri(uri: str) -> bool:
    if not uri or any(ch.isspace() for ch in uri):
        return False
    lowered = uri.lower()
    if lowered.startswith(_BLOCKED_URI_SCHEMES):
        return False
    return (
        "://" in uri
        or lowered.startswith(("mailto:", "tel:", "sms:", "geo:", "market:", "whatsapp:", "spotify:"))
    )


def instant_parse(raw: str) -> Optional[Dict[str, Any]]:
    """Stardive-style instant command: local grammar, under a millisecond."""
    if not raw:
        return None
    raw_phrase = re.sub(r"^please\s+", "", raw.strip(), flags=re.I).strip()
    phrase = _prepare_phrase(raw)
    if not phrase:
        return None
    lower = phrase.lower()
    # Deep links / URLs before open_app so URLs are not treated as apps.
    deep = _DEEP_LINK.match(raw_phrase)
    if deep:
        uri = strip_quotes(deep.group(1).strip())
        if _is_deep_link_uri(uri):
            return {"action": "open_deep_link", "params": {"uri": uri}}
    candidate_uri = strip_quotes(re.sub(
        r"^(?:open|kholo|khol\s+do|launch|go\s+to)\s+", "", raw_phrase, flags=re.I
    ).strip())
    if _is_deep_link_uri(candidate_uri):
        return {"action": "open_deep_link", "params": {"uri": candidate_uri}}
    # Custom voice macros.
    for pattern in _MACRO_DEF_PATTERNS:
        m = pattern.match(raw_phrase)
        if m:
            name = re.sub(r"\s+", " ", re.sub(r"[^\w\s]", " ", m.group(1).lower())).strip()
            goal = m.group(2).strip()
            if name and goal:
                return {"action": "define_macro", "params": {"name": name, "goal": goal}}
    m = _MACRO_DELETE.match(raw_phrase)
    if m:
        name = (m.group(1) or m.group(2) or "").strip().strip("'\"")
        name = re.sub(r"\s+", " ", re.sub(r"[^\w\s]", " ", name.lower())).strip()
        if name:
            return {"action": "delete_macro", "params": {"name": name}}
    m = (_MACRO_RUN_PREFIX.match(raw_phrase) or _MACRO_RUN_SUFFIX.match(raw_phrase)
         or _MACRO_RUN_BARE.match(raw_phrase))
    if m:
        name = m.group(1).strip()
        name = re.sub(r"\s+", " ", re.sub(r"[^\w\s]", " ", name.lower())).strip()
        if name:
            return {"action": "run_macro", "params": {"name": name}}
    # Study-Mode Voice Notes.
    if _STUDY_MODE_ON.match(lower):
        return {"action": "study_mode_on", "params": {}}
    if _STUDY_MODE_OFF.match(lower):
        return {"action": "study_mode_off", "params": {}}
    m = _STUDY_NOTE.match(phrase)
    if m:
        note = strip_quotes(m.group(1).strip())
        if note:
            return {"action": "study_note", "params": {"text": note}}
    if _GESTURE_STRAIGHT.match(lower):
        return {"action": "set_gesture_mode", "params": {"mode": "straight"}}
    if _GESTURE_HUMAN_CURVE.match(lower):
        return {"action": "set_gesture_mode", "params": {"mode": "human_curve"}}
    if _GESTURE_ORBIT_ARC.match(lower):
        return {"action": "set_gesture_mode", "params": {"mode": "orbit_arc"}}
    if _LIVE_VOICE_ON.match(lower):
        return {"action": "set_live_mode", "params": {"enabled": True}}
    if _LIVE_VOICE_OFF.match(lower):
        return {"action": "set_live_mode", "params": {"enabled": False}}
    if _QUICK_WRITE_ON.match(lower):
        return {"action": "set_quick_write", "params": {"enabled": True}}
    if _QUICK_WRITE_OFF.match(lower):
        return {"action": "set_quick_write", "params": {"enabled": False}}
    if _COACH_MODE_ON.match(lower):
        return {"action": "set_coach_mode", "params": {"enabled": True}}
    if _COACH_MODE_OFF.match(lower):
        return {"action": "set_coach_mode", "params": {"enabled": False}}
    if _HAND_TO_USER.match(lower):
        return {"action": "hand_to_user", "params": {"reason": "user asked to take over"}}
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
            lowered = text.lower()
            if any(hint in lowered for hint in (
                "search", "dhundo", "dhondo", "khojo", "dikhao", "kholo", "jaakar", "find"
            )):
                text = clean_search_query(text)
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
                f"Cannot reach Stardive at {base_url} ({reason}). "
                "Enable the app's Accessibility service 'Stardive Screen Agent' and keep the app installed."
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
    {"name": "phone_health", "description": "Check whether the local Stardive agent is reachable on 127.0.0.1:8765.",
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
    {"name": "tap_id", "description": "Tap the Set-of-Mark element [id] from the annotated screenshot or element list.",
     "inputSchema": _schema({"id": {"type": "integer"}, **_DRY}, ["id"])},
    {"name": "scroll_until_found", "description": "Scroll down up to 4 times until visible text appears.",
     "inputSchema": _schema({"text": {"type": "string"}, "dry_run": _DRY["dry_run"]}, ["text"])},
    {"name": "notifications", "description": "Open the Android notification shade.",
     "inputSchema": _schema({"dry_run": _DRY["dry_run"]})},
    {"name": "show_numbers", "description": "Show numbered badges on visible clickable elements.",
     "inputSchema": _schema({"dry_run": _DRY["dry_run"]})},
    {"name": "hide_numbers", "description": "Hide numbered badges.",
     "inputSchema": _schema({"dry_run": _DRY["dry_run"]})},
    {"name": "volume_up", "description": "Raise media volume.", "inputSchema": _schema({"dry_run": _DRY["dry_run"]})},
    {"name": "volume_down", "description": "Lower media volume.", "inputSchema": _schema({"dry_run": _DRY["dry_run"]})},
    {"name": "mute", "description": "Mute media volume.", "inputSchema": _schema({"dry_run": _DRY["dry_run"]})},
    {"name": "flashlight_on", "description": "Turn the flashlight on safely.", "inputSchema": _schema({"dry_run": _DRY["dry_run"]})},
    {"name": "flashlight_off", "description": "Turn the flashlight off safely.", "inputSchema": _schema({"dry_run": _DRY["dry_run"]})},
    {"name": "update_plan", "description": "Update the agent self-checklist (up to 30 steps) with optional progress.",
     "inputSchema": _schema({"steps": {"type": "array", "items": {"type": "string"}, "maxItems": 30},
                             "current_step": {"type": "integer", "default": 0},
                             "dry_run": _DRY["dry_run"]})},
    {"name": "zoom_region", "description": "Crop and zoom a screen region 2x for tiny text (x1,y1,x2,y2).",
     "inputSchema": _schema({"x1": {"type": "integer"}, "y1": {"type": "integer"},
                             "x2": {"type": "integer"}, "y2": {"type": "integer"},
                             "dry_run": _DRY["dry_run"]}, ["x1", "y1", "x2", "y2"])},
    {"name": "open_deep_link", "description": "Open a deep link or URL with an allowed scheme (https://, mailto:, tel:, ...).",
     "inputSchema": _schema({"uri": {"type": "string"}, "dry_run": _DRY["dry_run"]}, ["uri"])},
    {"name": "hand_to_user", "description": "Pause the task and hand control to the user for password/OTP/banking steps.",
     "inputSchema": _schema({"reason": {"type": "string"}, "dry_run": _DRY["dry_run"]})},
    {"name": "open_adfree_browser", "description": "Open a URL in Stardive's built-in ad-free AI browser (network + cosmetic blocking).",
     "inputSchema": _schema({"url": {"type": "string"}, "dry_run": _DRY["dry_run"]}, ["url"])},
    {"name": "extract_web_elements", "description": "Extract compact numbered interactive DOM elements from the ad-free browser.",
     "inputSchema": _schema({"dry_run": _DRY["dry_run"]})},
    {"name": "click_web_id", "description": "Click element [id] returned by extract_web_elements in the ad-free browser.",
     "inputSchema": _schema({"id": {"type": "integer"}, "dry_run": _DRY["dry_run"]}, ["id"])},
    {"name": "type_web_id", "description": "Type text into element [id] returned by extract_web_elements in the ad-free browser.",
     "inputSchema": _schema({"id": {"type": "integer"}, "text": {"type": "string"}, "dry_run": _DRY["dry_run"]}, ["id", "text"])},
    {"name": "human_tap", "description": "Tap pixel (x, y) with the Stardive human gesture engine (straight, human_curve or orbit_arc mode).",
     "inputSchema": _schema({"x": {"type": "integer"}, "y": {"type": "integer"},
                             "mode": {"type": "string", "enum": ["straight", "human_curve", "orbit_arc"]}, **_DRY}, ["x", "y"])},
    {"name": "human_swipe", "description": "Swipe from (x1, y1) to (x2, y2) with human-like curve or orbit-arc physics.",
     "inputSchema": _schema({"x1": {"type": "integer"}, "y1": {"type": "integer"},
                             "x2": {"type": "integer"}, "y2": {"type": "integer"},
                             "duration_ms": {"type": "integer", "default": 300},
                             "mode": {"type": "string", "enum": ["straight", "human_curve", "orbit_arc"]}, **_DRY}, ["x1", "y1", "x2", "y2"])},
    {"name": "scroll", "description": "Scroll the screen down or up using the human gesture engine.",
     "inputSchema": _schema({"direction": {"type": "string", "enum": ["down", "up"], "default": "down"}, **_DRY})},
    {"name": "instant_cmd", "description": "Stardive instant command (e.g. 'scroll down', 'tap Settings', 'back', 'read screen', 'open link https://...', 'save macro morning ...').",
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
    if name in ("scroll_down", "scroll_up", "back", "home", "recents",
                "notifications", "show_numbers", "hide_numbers", "volume_up",
                "volume_down", "mute", "flashlight_on", "flashlight_off"):
        return agent_command(base_url, name, dry_run=dry, confirm=confirm, token=token)
    if name == "tap_id":
        tid = int(args.get("id", args.get("target_id", 0)))
        if tid <= 0:
            return {"ok": False, "error": "tap_id requires a positive id"}
        return agent_command(base_url, "tap_id", dry_run=dry, confirm=confirm,
                             params={"id": tid}, token=token)
    if name == "scroll_until_found":
        return agent_command(base_url, "scroll_until_found", dry_run=dry, confirm=confirm,
                             params={"text": str(args.get("text", ""))}, token=token)
    if name == "update_plan":
        steps = args.get("steps") or args.get("plan") or []
        if not isinstance(steps, list):
            return {"ok": False, "error": "update_plan steps must be a list"}
        steps = [str(s).strip() for s in steps if str(s).strip()][:MAX_PLAN_STEPS]
        return agent_command(base_url, "update_plan", dry_run=dry, confirm=confirm,
                             params={"steps": steps,
                                     "current_step": max(0, int(args.get("current_step", 0)))},
                             token=token)
    if name == "zoom_region":
        try:
            region = {k: int(args.get(k, -1)) for k in ("x1", "y1", "x2", "y2")}
        except (TypeError, ValueError):
            return {"ok": False, "error": "zoom_region coordinates must be integers"}
        if any(v < 0 for v in region.values()):
            return {"ok": False, "error": "zoom_region requires non-negative x1,y1,x2,y2"}
        return agent_command(base_url, "zoom_region", dry_run=dry, confirm=confirm,
                             params=region, token=token)
    if name == "open_adfree_browser":
        url = str(args.get("url", args.get("uri", ""))).strip()
        if not url:
            return {"ok": False, "error": "open_adfree_browser requires a url"}
        if not url.startswith(("http://", "https://")):
            url = "https://" + url
        return agent_command(base_url, "open_adfree_browser", dry_run=dry, confirm=confirm,
                             params={"url": url}, token=token)
    if name == "extract_web_elements":
        return agent_command(base_url, "extract_web_elements", dry_run=dry, confirm=confirm,
                             token=token)
    if name in ("click_web_id", "type_web_id"):
        try:
            wid = int(args.get("id", 0))
        except (TypeError, ValueError):
            return {"ok": False, "error": f"{name} requires an integer id"}
        if wid <= 0:
            return {"ok": False, "error": f"{name} requires a positive id"}
        params = {"id": wid}
        if name == "type_web_id":
            text = str(args.get("text", ""))
            if not text:
                return {"ok": False, "error": "type_web_id requires text"}
            params["text"] = text
        return agent_command(base_url, name, dry_run=dry, confirm=confirm,
                             params=params, token=token)
    if name == "open_deep_link":
        uri = str(args.get("uri", args.get("url", ""))).strip()
        if not _is_deep_link_uri(uri):
            return {"ok": False, "error": "open_deep_link requires an allowed uri with a scheme"}
        return agent_command(base_url, "open_deep_link", dry_run=dry, confirm=confirm,
                             params={"uri": uri}, token=token)
    if name == "hand_to_user":
        return agent_command(base_url, "hand_to_user", dry_run=dry, confirm=confirm,
                             params={"reason": str(args.get("reason", ""))}, token=token)
    if name == "type_text":
        return agent_command(base_url, "type_text", dry_run=dry, confirm=confirm,
                             params={"text": str(args.get("text", ""))}, token=token)
    if name == "open_app":
        app = str(args.get("app", args.get("text", "")))
        return agent_command(base_url, "open_app", dry_run=dry, confirm=confirm,
                             params={"app": app}, token=token)
    if name == "human_tap":
        x = int(args.get("x", -1))
        y = int(args.get("y", -1))
        if x < 0 or y < 0:
            return {"ok": False, "error": "human_tap requires non-negative x,y"}
        params = {"x": x, "y": y}
        if args.get("mode"):
            params["mode"] = str(args.get("mode"))
        return agent_command(base_url, "human_tap", dry_run=dry, confirm=confirm,
                             params=params, token=token)
    if name == "human_swipe":
        x1 = int(args.get("x1", -1))
        y1 = int(args.get("y1", -1))
        x2 = int(args.get("x2", -1))
        y2 = int(args.get("y2", -1))
        if min(x1, y1, x2, y2) < 0:
            return {"ok": False, "error": "human_swipe requires non-negative x1,y1,x2,y2"}
        params = {"x1": x1, "y1": y1, "x2": x2, "y2": y2,
                  "duration_ms": max(120, min(2000, int(args.get("duration_ms", 300))))}
        if args.get("mode"):
            params["mode"] = str(args.get("mode"))
        return agent_command(base_url, "human_swipe", dry_run=dry, confirm=confirm,
                             params=params, token=token)
    if name == "scroll":
        direction = str(args.get("direction", "down")).strip().lower()
        if direction not in ("down", "up"):
            direction = "down"
        return agent_command(base_url, "scroll", dry_run=dry, confirm=confirm,
                             params={"direction": direction}, token=token)
    if name == "instant_cmd":
        phrase = str(args.get("phrase", ""))
        parsed = instant_parse(phrase)
        if parsed is None:
            return {"ok": False, "error": f"not an instant command: {phrase!r}",
                    "hint": "Use a model or decide for natural language."}
        if parsed["action"] in LOCAL_VOICE_ACTIONS:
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
    parser = argparse.ArgumentParser(description="Stardive v1.3.0 MCP server (loopback HTTP transport)")
    parser.add_argument("--url", default=DEFAULT_URL, help="agent base URL (default %(default)s)")
    parser.add_argument("--token", default=None,
                        help="bearer token (default: SKY_PILOT_TOKEN from .env)")
    parser.add_argument("--health", action="store_true", help="print agent health and exit")
    parser.add_argument("--version", action="store_true", help="print version and exit")
    args = parser.parse_args(argv)
    if args.version:
        print(f"stardive {VERSION}")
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
