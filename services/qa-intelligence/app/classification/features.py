import math
import re
from difflib import SequenceMatcher

VERSION = "features-2"

_STEP = re.compile(r"^Step ([A-Z])(\d+): ")
_COMPARED = re.compile(r" Expected: (.*?)\. Actual: (.*)\.$", re.S)
_QUOTED = re.compile(r"“(.*)”", re.S)
_ADDRESS = re.compile(r"^The address is (\S+)$")
_TIMES = re.compile(r"^Is there (\d+) times$")
_KINDS = (
    ("price", re.compile(r"^-?[$€£]\s?[\d.,]+$")),
    ("number", re.compile(r"^-?[\d.,]+$")),
    ("path", re.compile(r"^/\S*$")),
    ("matches", re.compile(r"^\d+ matches$")),
    ("hidden", re.compile(r"^hidden$")),
    ("text with a number", re.compile(r"\d")),
)


def _kind(value: str | None) -> str:
    if value is None:
        return "none"
    return next((name for name, pattern in _KINDS if pattern.search(value)), "text" if value.strip() else "empty")


def _compared(message: str) -> tuple[str, str | None, str | None]:
    found = _COMPARED.search(message)
    if not found:
        return message, None, None
    wanted, actual = found.groups()
    for pattern in (_QUOTED, _ADDRESS, _TIMES):
        if value := pattern.search(wanted):
            return message[:found.start()], value.group(1), actual
    return message[:found.start()], None, actual


_STATUS = {"500": "HTTP 500", "502": "HTTP gateway", "503": "HTTP gateway", "504": "HTTP gateway", "401": "HTTP refused", "403": "HTTP refused", "404": "HTTP 404"}


def error_kind(error_type: str) -> str:
    if not error_type.startswith("HTTP_"):
        return error_type
    status = error_type.removeprefix("HTTP_")
    return _STATUS.get(status, f"HTTP {status[:1]}xx")


def extract(failure: dict) -> dict:
    message = failure["errorMessageRedacted"]
    phase = _STEP.match(message)
    sentence, wanted, actual = _compared(_STEP.sub("", message))
    statuses = failure["httpStatusCounts"]
    answers = sum(statuses.values())
    matches = failure.get("locatorMatchCount")
    facts = {
        "action": failure["failedAction"],
        "error": error_kind(failure["errorType"]),
        "phase": {"S": "step", "A": "expected result"}.get(phase.group(1), "other") if phase else "other",
        "place": math.log1p(int(phase.group(2))) if phase else 0.0,
        "matches": "not counted" if matches is None else "none" if matches == 0 else "one" if matches == 1 else "several",
        "wanted": _kind(wanted),
        "seen": _kind(actual),
        "timeout": float(failure["timeout"]),
        "networkFailure": float(failure["networkFailure"]),
        "consoleErrors": math.log1p(failure["consoleErrorCount"]),
        "anyConsoleError": float(failure["consoleErrorCount"] > 0),
        "noAnswer": float(answers == 0),
        "answers": math.log1p(answers),
        "seconds": math.log1p(failure["durationMs"] / 1000),
    }
    for group in ("3xx", "4xx", "5xx"):
        facts[f"any{group}"] = float(statuses.get(group, 0) > 0)
        facts[f"share{group}"] = statuses.get(group, 0) / answers if answers else 0.0
    facts["errorAndPhase"] = f"{facts['error']}, {facts['phase']}"
    facts["wantedAndSeen"] = f"{facts['wanted']}, {facts['seen']}"
    facts["onlyThePageComplains"] = float(failure["consoleErrorCount"] > 0 and answers == statuses.get("2xx", 0) and not failure["networkFailure"])
    facts["nothingComplains"] = float(failure["consoleErrorCount"] == 0 and answers == statuses.get("2xx", 0) and not failure["networkFailure"] and not failure["timeout"])
    if wanted is not None and actual is not None and facts["seen"] != "matches":
        facts["alike"] = SequenceMatcher(None, wanted.lower(), actual.lower()).ratio()
        facts["sameButCase"] = float(wanted.lower() == actual.lower())
        facts["partOfIt"] = float(wanted != actual and (wanted in actual or actual in wanted))
    return {"text": re.sub(r"\d+", "#", sentence), "facts": facts}


def texts(rows: list[dict]) -> list[str]:
    return [row["text"] for row in rows]


def facts(rows: list[dict]) -> list[dict]:
    return [row["facts"] for row in rows]
