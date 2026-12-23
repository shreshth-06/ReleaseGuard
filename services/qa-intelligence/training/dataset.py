import hashlib
import json
import random
import re
from collections import Counter, defaultdict
from pathlib import Path

FOLDER = Path(__file__).resolve().parents[1] / "datasets/failure-classification"
VERSION = "failures-2"
SEED = 20261220
PER_LABEL = 135
TEST_FAMILIES = 6
LABELS = ("APPLICATION_BUG", "ENVIRONMENT_FAILURE", "NETWORK_FAILURE", "TEST_SCRIPT_ERROR")
SPLITS = ("train", "validation", "test")

FAMILIES = {
    "gateway-error-page": ("gateway-502", "gateway-503", "doc-504"), "gateway-error-api": ("api-502", "api-503", "api-504"), "page-refused": ("doc-401", "doc-403"),
    "account-refused": ("no-account", "account-locked"), "total-wrong": ("total-off", "total-zero", "order-wrong", "discount-ignored"),
    "search-wrong": ("search-ignored", "same-page", "search-empty"), "cart-page-broken": ("cart-page-500", "cart-page-404"),
    "page-connection-cut": ("doc-reset", "doc-empty", "all-reset", "later-doc-reset", "products-doc-reset"), "page-hangs": ("doc-hang", "doc-drip", "doc-cut", "later-doc-hang"),
    "quote-cut": ("quote-reset", "quote-empty"), "wrong-element-name": ("misspelt-name", "outdated-name", "wrong-label", "shortened-name"),
    "another-page": ("other-app", "maintenance", "directory-listing"), "wrong-amount": ("wrong-number", "wrong-sum"), "wrong-format": ("wrong-format", "punctuation"),
    "wrong-kind-of-element": ("wrong-kind-of-element", "impossible-action"),
}
FAMILY_OF = {fault: family for family, faults in FAMILIES.items() for fault in faults}
WORDS = ("Blue Lamp", "Monthly report", "Open invoices", "Delivery note", "Guest", "Ready", "Archive", "Order history", "New message", "City map")


def family(scenario: str) -> str:
    return FAMILY_OF.get(scenario, scenario)


def split(rows: list[dict], seed: int = SEED) -> dict[str, str]:
    names, old = defaultdict(set), set()
    for row in rows:
        names[row["label"]].add(row["family"])
        if row["collection"] == 1:
            old.add((row["label"], row["family"]))
    result = {}
    for label in sorted(names):
        chance = random.Random(f"{seed}/{label}")
        test = set(chance.sample(sorted(n for n in names[label] if (label, n) not in old), TEST_FAMILIES))
        rest = sorted(names[label] - test)
        validation = set(chance.sample(rest, round(len(rest) / 4)))
        for name in names[label]:
            result[f"{label}/{name}"] = "test" if name in test else "validation" if name in validation else "train"
    return result


def vary(row: dict, number: int, chance: random.Random) -> dict:
    failure = json.loads(json.dumps(row["failure"]))
    word, factor = chance.choice(WORDS), chance.choice((0.35, 0.5, 2, 3, 7))
    message = failure["errorMessageRedacted"]
    message = re.sub(r"\$([\d,]+\.\d\d)", lambda m: f"${float(m[1].replace(',', '')) * factor:,.2f}", message)
    message = message.replace("Trail Backpack", word).replace("Test Shopper", word).replace("8 products", f"{8 * int(factor + 1)} products")
    message = re.sub(r"(The address is |Actual: )/", r"\1/app/", message)
    failure["errorMessageRedacted"] = message
    failure["durationMs"] = int(failure["durationMs"] * chance.uniform(0.5, 2.5)) + chance.randint(0, 400)
    if failure["httpStatusCounts"].get("2xx", 0) > 1:
        failure["httpStatusCounts"]["2xx"] += chance.randint(0, 12)
    if failure["consoleErrorCount"] > 0:
        failure["consoleErrorCount"] += chance.choice((0, 0, 1, 2))
    return {**row, "id": f"{row['id']}~{number}", "origin": "SYNTHETIC_VARIATION", "synthetic": True, "parent": row["id"], "failure": failure}


def build() -> list[dict]:
    real = [json.loads(line) for line in (FOLDER / "real.jsonl").read_text().splitlines()]
    for row in real:
        row["family"] = family(row["scenario"])
        row["parent"] = None
    chance = random.Random(SEED)
    rows = list(real)
    for label in LABELS:
        mine = [r for r in real if r["label"] == label]
        by_family = defaultdict(list)
        for row in mine:
            by_family[row["family"]].append(row)
        queue = sorted(by_family)
        chance.shuffle(queue)
        for i in range(max(0, PER_LABEL - len(mine))):
            rows.append(vary(chance.choice(by_family[queue[i % len(queue)]]), i + 1, chance))
    parts = split(real)
    for row in rows:
        row["split"] = parts[f"{row['label']}/{row['family']}"]
    return sorted(rows, key=lambda r: r["id"])


def digest(path: Path) -> str:
    return "sha256:" + hashlib.sha256(path.read_bytes()).hexdigest()


def load() -> list[dict]:
    return [json.loads(line) for line in (FOLDER / "dataset.jsonl").read_text().splitlines()]


def main() -> None:
    rows = build()
    path = FOLDER / "dataset.jsonl"
    path.write_text("".join(json.dumps(r, sort_keys=True, ensure_ascii=False) + "\n" for r in rows))
    counts = {s: {l: Counter("synthetic" if r["synthetic"] else "real" for r in rows if r["split"] == s and r["label"] == l) for l in LABELS} for s in SPLITS}
    manifest = {
        "version": VERSION, "seed": SEED, "sha256": digest(path), "realSha256": digest(FOLDER / "real.jsonl"), "rows": len(rows),
        "real": sum(not r["synthetic"] for r in rows), "synthetic": sum(r["synthetic"] for r in rows), "byLabel": dict(Counter(r["label"] for r in rows)),
        "byOrigin": dict(Counter(r["origin"] for r in rows)), "bySplit": counts,
        "families": {s: {l: sorted({r["family"] for r in rows if r["split"] == s and r["label"] == l}) for l in LABELS} for s in SPLITS},
    }
    (FOLDER / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print(json.dumps({k: v for k, v in manifest.items() if k != "families"}, indent=1))


if __name__ == "__main__":
    main()
