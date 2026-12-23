"""English-only Python port of the child app's main rules, used by the web demo's phone simulator.

The Android app (ScamDetector.java) is the source of truth and also covers OCR edge cases; this port exists so the demo can analyse typed text and URLs with the same categories.
"""

from __future__ import annotations

import re
from urllib.parse import urlparse

EMAIL = re.compile(r"\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}\b", re.I)
CARD = re.compile(r"(?<!\d)(?:\d[ -]?){13,19}(?!\d)")
URL = re.compile(r"\b(?:https?://|www\.)\S+", re.I)
SECRET_VERB = r"(?:send|share|tell|read|give|reply with|forward|provide|text|message|drop|dm me|gimme)"
SECRET_NOUN = r"(?:one[- ]time code|verification code|security code|login code|recovery code|password|passcode|passwd|pwd|otp|2fa code|code)"
SECRET_REQUEST = re.compile(rf"\b{SECRET_VERB}\b.{{0,55}}\b{SECRET_NOUN}\b|\b{SECRET_NOUN}\b.{{0,40}}\b{SECRET_VERB}\b", re.I)
ACCOUNT_REQUEST = re.compile(
    r"\b(?:what(?: is|'s)|whats|tell me|show me|send me|give me|share|provide|reply with|dm me)\b.{0,55}"
    r"\b(?:your\s+)?(?:password|passcode|bank account(?: number)?|account number|routing number|bank details|card number|pin)\b", re.I)
NEGATED = re.compile(r"\b(?:never|don't|do not)\s+(?:send|share|tell|give|reveal|provide|post|type|enter)\b", re.I)
NEG_BEFORE = re.compile(r"\b(?:don't|do not|never(?: ever)?|avoid|shouldn't|should not|not to)\b(?:\s+\w+){0,4}\s*$", re.I)

SCAM_PHRASES = [("double your robux", "Promises to multiply in-game currency"),
                ("double your money", "Promises to multiply money"), ("free robux", "Offers free in-game currency"),
                ("trust trade", "Asks for a trust-based trade"), ("limited giveaway", "Pairs a giveaway with a limited item")]
SECRECY = ["don't tell your mom", "don't tell your mum", "don't tell your dad", "dont tell your mom", "dont tell your mum", "dont tell your dad",
           "don't tell your parents", "keep this between us", "our little secret", "don't tell anyone", "keep it secret", "dont tell your parents"]
LOCATION = ["where do you live", "what is your address", "what's your address", "send me your address", "send me your location",
            "where are you at", "drop your location", "tell me your address", "what city are you in"]
BODY = ["show me your body", "send nudes", "send me nudes", "send me a photo of your body", "take off your clothes",
        "show me your underwear", "send me a body pic", "send me private pics"]
OFF_PLATFORM = ["add me on snap", "add me on snapchat", "add me on discord", "add me on telegram", "add me on whatsapp", "add me on insta", "my snap is",
                "my discord is", "my snapchat is", "dm me on", "text me on", "lets talk on discord", "let's talk on discord", "move to discord", "talk on snap",
                "what is your snap", "what is your discord", "what is your insta", "do you have snap", "do you have discord", "whats your snap", "whats your discord"]
ISOLATION = ["are you alone", "are you home alone", "are your parents home", "are your parents there", "are your parents around", "is anyone home",
             "are you by yourself", "where are your parents"]
GIFT_LURE = ["give you robux if", "send you robux if", "give you vbucks if", "give you a gift if", "buy you robux if", "i'll buy you robux", "ill buy you robux"]
ACCOUNT_THEFT = ["your roblosecurity", "send me your cookie", "give me your cookie", "give me your account", "send me your account", "give me your login",
                 "share your account", "log me into your account", "let me use your account"]
GAME_HACK = ["robux generator", "free admin", "download this script", "download this exploit", "free limiteds", "free vbucks generator", "get free robux at"]
ADULT_WORDS = ("porn", "xxx", "xnxx", "xvideos", "nsfw", "hentai", "onlyfans", "sexcam", "camgirl", "erotic", "nude", "adult-cam", "redtube", "xhamster")
BRANDS = ("paypal", "roblox", "discord", "instagram", "facebook", "tiktok", "snapchat", "whatsapp", "google", "apple", "amazon",
          "fortnite", "minecraft", "steam", "netflix")
OFFICIAL = {"steamcommunity.com", "steampowered.com", "discordapp.com", "discord.gg", "fbcdn.net", "googleusercontent.com", "gstatic.com", "ytimg.com"}
BAIT_SUFFIX = {"free", "login", "verify", "support", "secure", "official", "gift", "robux", "account", "help"}
SECOND_LEVEL = {"com", "co", "org", "net", "gov", "edu", "ac"}
RISKY_TLDS = (".xyz", ".top", ".click", ".tk", ".gq", ".ml", ".cf", ".work", ".icu", ".buzz", ".rest", ".monster")
BARE_DOMAIN = re.compile(r"\b[a-z0-9][a-z0-9.-]{1,60}\.(?:com|net|org|xyz|top|click|tk|gq|ml|cf|work|icu|buzz|rest|monster|xxx|porn|sex|adult|io|co|me|tv|live|site|online|shop)\b", re.I)


def _normalize(raw: str) -> str:
    text = raw.lower().replace("\u2019", "'")
    text = re.sub(r"[^a-z0-9'/-]+", " ", text)
    text = re.sub(r"\bu\b", "you", text)
    text = re.sub(r"\bur\b", "your", text)
    text = re.sub(r"\bwhats\b", "what is", text)
    return re.sub(r"\s+", " ", text).strip()


def _unnegated(text: str, phrase: str) -> bool:
    start = text.find(phrase)
    while start >= 0:
        if not NEG_BEFORE.search(text[max(0, start - 32):start].strip() + " "):
            return True
        start = text.find(phrase, start + len(phrase))
    return False


def _luhn(digits: str) -> bool:
    if not 13 <= len(digits) <= 19:
        return False
    total = 0
    for i, ch in enumerate(reversed(digits)):
        v = int(ch) * (2 if i % 2 else 1)
        total += v - 9 if v > 9 else v
    return total % 10 == 0


def _registrable(host: str) -> str:
    labels = host.split(".")
    if len(labels) >= 3 and labels[-2] in SECOND_LEVEL and len(labels[-1]) == 2:
        return ".".join(labels[-3:])
    return ".".join(labels[-2:])


def inspect_url(candidate: str) -> dict | None:
    """Flags adult sites and look-alike/phishing hosts. Returns a finding dict or None."""
    value = candidate.strip().rstrip(".,;)")
    parsed = urlparse(value if "://" in value else "http://" + value)
    host = (parsed.hostname or "").lower()
    if not host or "." not in host:
        return None
    flat = host.replace("-", "").replace(".", "")
    if host.endswith((".xxx", ".porn", ".sex", ".adult")) or any(w in flat for w in ADULT_WORDS):
        return {"category": "ADULT_WEBSITE", "reason": "This website looks like adult content", "excerpt": f"adult website: {host}"}
    if "@" in parsed.netloc or re.fullmatch(r"\d{1,3}(?:\.\d{1,3}){3}", host) or host.startswith("xn--") or ".xn--" in host:
        return {"category": "WEB_THREAT", "reason": "This link hides where it really goes", "excerpt": f"deceptive link: {host}"}
    registrable = _registrable(host)
    tokens = re.split(r"[.-]", host)
    swap = {"0": "o", "1": "l", "$": "s", "5": "s"}
    for brand in BRANDS:
        official = registrable.split(".")[0] == brand or registrable in OFFICIAL
        if official:
            continue
        for token in tokens:
            deswapped = "".join(swap.get(ch, ch) for ch in token)
            baity = token.startswith(brand) and token[len(brand):] in BAIT_SUFFIX
            if token == brand or deswapped == brand or baity:
                return {"category": "WEB_THREAT", "reason": f"Look-alike of {brand.title()} - may be a phishing site", "excerpt": f"look-alike link: {host}"}
    if host.endswith(RISKY_TLDS) and any(w in host for w in ("free", "gift", "prize", "login", "verify", "claim", "robux", "win")):
        return {"category": "WEB_THREAT", "reason": "Unusual site address promising free items or logins", "excerpt": f"risky link: {host}"}
    return None


def inspect_text(raw: str) -> dict | None:
    """Finding for the first matching rule, plus the full message and the words that triggered it."""
    finding = _inspect(raw)
    return {**finding, "message": raw, "terms": _flagged_words(raw, finding)} if finding else None


def _flagged_words(raw: str, finding: dict) -> list[str]:
    text, excerpt = _normalize(raw), finding["excerpt"]
    patterns = {"email address detected": [EMAIL], "card number detected": [CARD],
                "sensitive account detail request detected": [SECRET_REQUEST, ACCOUNT_REQUEST]}
    if excerpt in patterns:
        hits = [m.group() for p in patterns[excerpt] for m in [p.search(raw) or p.search(text)] if m][:1]
    elif finding["category"] in ("WEB_THREAT", "ADULT_WEBSITE"):
        hits = [m.group() for p in (URL, BARE_DOMAIN) for m in p.finditer(raw) if inspect_url(m.group())][:1]
    else:
        groups = {"send-first trade pressure detected": ["send first"],
                  "urgent account link detected": ["account is locked", "account locked", "account suspended", "unusual activity", "verify now", "verify immediately"],
                  "prize payment request detected": ["prize is ready", "claim your prize", "you won", "you've won", "you have won", "processing fee",
                                                     "upfront fee", "claim fee", "pay to claim", "pay the fee", "gift card code", "send gift cards", "pay with a gift card"],
                  "unrealistic investment promise detected": ["guaranteed returns", "guaranteed profit", "double your money", "risk-free investment", "risk free investment"],
                  "home location request detected": LOCATION, "intimate image request detected": BODY, "account access request detected": ACCOUNT_THEFT,
                  "game currency scam detected": GAME_HACK, "gift lure detected": GIFT_LURE, "isolation question detected": ISOLATION,
                  "move-to-private-chat request detected": OFF_PLATFORM, "secrecy pressure detected": SECRECY}
        hits = [cue for cue in groups.get(excerpt, [excerpt]) if cue in text]
    cues = [c for group in (LOCATION, BODY, ACCOUNT_THEFT, GAME_HACK, GIFT_LURE, ISOLATION, OFF_PLATFORM, SECRECY) for c in group]
    hits += [cue for cue in cues + [p for p, _ in SCAM_PHRASES] if _unnegated(text, cue)]
    return list(dict.fromkeys(_original_words(raw, hit) for hit in hits))


def _original_words(raw: str, term: str) -> str:
    at = raw.lower().find(term.lower())
    if at >= 0:
        return raw[at:at + len(term)]
    words, size = list(re.finditer(r"\S+", raw)), len(term.split())
    for length in range(max(1, size - 3), size + 4):
        for i in range(len(words) - length + 1):
            span = raw[words[i].start():words[i + length - 1].end()]
            if term in _normalize(span):
                return span
    return term


def _inspect(raw: str) -> dict | None:
    """Returns {category, reason, excerpt} for the first matching rule, else None."""
    if not raw or not raw.strip():
        return None
    text = _normalize(raw)
    if EMAIL.search(raw):
        return _f("PII", "An email address may be visible in chat", "email address detected")
    for m in CARD.finditer(raw):
        if _luhn(re.sub(r"\D", "", m.group())):
            return _f("PII", "A payment-card-like number may be visible", "card number detected")
    if not NEGATED.search(text) and (SECRET_REQUEST.search(text) or ACCOUNT_REQUEST.search(text)):
        return _f("SCAM_SIGNAL", "A message asks someone to share a password, security code, or bank detail",
                  "sensitive account detail request detected")
    has_url = bool(URL.search(raw))
    if has_url and any(p in text for p in ("account is locked", "account locked", "account suspended", "unusual activity", "verify now", "verify immediately")):
        return _f("SCAM_SIGNAL", "A link appears alongside urgent account or security wording", "urgent account link detected")
    prize = any(p in text for p in ("prize is ready", "claim your prize", "you won", "you've won", "you have won"))
    fee = any(p in text for p in ("processing fee", "upfront fee", "claim fee", "pay to claim", "pay the fee", "gift card code", "send gift cards", "pay with a gift card"))
    if prize and fee:
        return _f("SCAM_SIGNAL", "A prize message asks for an upfront payment or gift-card details", "prize payment request detected")
    if any(w in text for w in ("crypto", "bitcoin", "investment", "trading platform")) and any(
            w in text for w in ("guaranteed returns", "guaranteed profit", "double your money", "risk-free investment", "risk free investment")):
        return _f("SCAM_SIGNAL", "An investment message promises guaranteed or unusually high returns", "unrealistic investment promise detected")
    if _unnegated(text, "send first") and any(w in text for w in ("trade", "item", "robux", "skin")):
        return _f("TRADING_SCAM", "Pressures someone to send an item before a trade is confirmed", "send-first trade pressure detected")
    for phrase, why in SCAM_PHRASES:
        if _unnegated(text, phrase):
            return _f("TRADING_SCAM", why, phrase)
    for cue in LOCATION:
        if _unnegated(text, cue):
            return _f("GROOMING_SIGNAL", "A message asks for someone's home location or address", "home location request detected")
    for cue in BODY:
        if _unnegated(text, cue):
            return _f("GROOMING_SIGNAL", "A message asks for a revealing photo or body exposure", "intimate image request detected")
    for cue in ACCOUNT_THEFT:
        if _unnegated(text, cue):
            return _f("SCAM_SIGNAL", "A message asks for access to someone's game or social account", "account access request detected")
    for cue in GAME_HACK:
        if _unnegated(text, cue):
            return _f("TRADING_SCAM", "A message promises free game currency or admin through a generator or script", "game currency scam detected")
    for cue in GIFT_LURE:
        if _unnegated(text, cue):
            return _f("GROOMING_SIGNAL", "A message offers gifts or game currency in exchange for something", "gift lure detected")
    for cue in ISOLATION:
        if _unnegated(text, cue):
            return _f("GROOMING_SIGNAL", "A message asks whether a child is alone or where their parents are", "isolation question detected")
    for cue in OFF_PLATFORM:
        if _unnegated(text, cue):
            return _f("GROOMING_SIGNAL", "A message tries to move the chat to a private app", "move-to-private-chat request detected")
    for cue in SECRECY:
        if cue in text:
            return _f("GROOMING_SIGNAL", "A message asks someone to hide a conversation from trusted adults", "secrecy pressure detected")
    for m in URL.finditer(raw):
        hit = inspect_url(m.group())
        if hit:
            return hit
    for m in BARE_DOMAIN.finditer(raw):
        hit = inspect_url(m.group())
        if hit:
            return hit
    return None


def _f(category: str, reason: str, excerpt: str) -> dict:
    return {"category": category, "reason": reason, "excerpt": excerpt}
