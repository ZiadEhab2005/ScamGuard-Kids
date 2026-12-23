"""Screen-time rules shared (by design) with app/.../ScreenTimePolicy.java. Keep both in step."""

from __future__ import annotations

DEFAULT_POLICY = {
    "dailyLimitMin": 120,
    "bedtimeEnabled": False,
    "bedStart": "21:00",
    "bedEnd": "07:00",
    "locked": False,
    "lockReason": "",
    "bonusMin": 0,
    "childAge": 10,
    "blurBadWords": True,
}

MIN_AGE, MAX_AGE = 5, 17   # ScamGuard Kids is for ages 5-17, from when children typically start using their own device


def age_band(age: int) -> str:
    return "young" if age <= 8 else "child" if age <= 12 else "teen"


def age_profile(age: int) -> dict:
    """Recommended starting rules for an age. Parents can still change every value (mirrors AgeProfile.java)."""
    band = age_band(age)
    return {"dailyLimitMin": {"young": 60, "child": 90, "teen": 150}[band],
            "bedStart": {"young": "19:30", "child": "20:30", "teen": "22:00"}[band], "bedEnd": "07:00",
            "bedtimeEnabled": True, "blurBadWords": True}


def parse_hhmm(value: str) -> int | None:
    try:
        hours, minutes = value.split(":")
        h, m = int(hours), int(minutes)
    except (ValueError, AttributeError):
        return None
    return h * 60 + m if 0 <= h < 24 and 0 <= m < 60 else None


def in_bedtime(start: int, end: int, now: int) -> bool:
    """Window may wrap midnight (21:00-07:00). Equal start/end means no window."""
    if start == end:
        return False
    return start <= now < end if start < end else now >= start or now < end


def evaluate(policy: dict, used_min: int, now_min: int) -> dict:
    """Returns {locked, reason, remainingMin}. Reasons: parent, bedtime, limit, ''."""
    limit = max(0, int(policy.get("dailyLimitMin", 0))) + max(0, int(policy.get("bonusMin", 0)))
    remaining = max(0, limit - max(0, used_min))
    if policy.get("locked"):
        return {"locked": True, "reason": "parent", "remainingMin": remaining}
    start, end = parse_hhmm(policy.get("bedStart", "")), parse_hhmm(policy.get("bedEnd", ""))
    if policy.get("bedtimeEnabled") and start is not None and end is not None and in_bedtime(start, end, now_min):
        return {"locked": True, "reason": "bedtime", "remainingMin": remaining}
    if used_min >= limit:
        return {"locked": True, "reason": "limit", "remainingMin": 0}
    return {"locked": False, "reason": "", "remainingMin": remaining}


def sanitize(update: dict, current: dict) -> dict:
    """Validates a parent's policy edit; unknown keys and bad values are ignored."""
    out = dict(current)
    age = update.get("childAge")
    if isinstance(age, int) and not isinstance(age, bool) and MIN_AGE <= age <= MAX_AGE:
        out["childAge"] = age
        if update.get("applyAgeDefaults") is True:
            out.update(age_profile(age))
    if isinstance(update.get("blurBadWords"), bool):
        out["blurBadWords"] = update["blurBadWords"]
    if isinstance(update.get("dailyLimitMin"), int) and not isinstance(update["dailyLimitMin"], bool):
        out["dailyLimitMin"] = min(max(update["dailyLimitMin"], 0), 1440)
    for key in ("bedtimeEnabled", "locked"):
        if isinstance(update.get(key), bool):
            out[key] = update[key]
    for key in ("bedStart", "bedEnd"):
        if isinstance(update.get(key), str) and parse_hhmm(update[key]) is not None:
            out[key] = update[key]
    if isinstance(update.get("lockReason"), str):
        out["lockReason"] = update["lockReason"][:120]
    return out
