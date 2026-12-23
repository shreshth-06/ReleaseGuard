import collections
import json
import sys
from pathlib import Path

folder, target, collection = Path(sys.argv[1]), Path(sys.argv[2]), int(sys.argv[3])
scenarios = {s["id"]: s for s in json.loads((folder / "scenarios.json").read_text())}
found = {}
for log in folder.glob("*.log"):
    for line in log.read_text().splitlines():
        if line.startswith("ROW "):
            row = json.loads(line[4:])
            found[row["id"]] = row
missing = sorted(set(scenarios) - set(found))
if missing:
    raise SystemExit(f"{len(missing)} scenarios gave no result: {missing[:5]}")
rows, outcome = [], collections.Counter()
for key, s in scenarios.items():
    result = found[key]
    outcome[s["label"], result["status"]] += 1
    if s["origin"] == "CONTROL":
        if result["status"] != "PASSED":
            raise SystemExit(f"{key} must pass without a fault, but: {result}")
    elif result["status"] in ("FAILED", "ERROR", "TIMED_OUT"):
        rows.append({"id": key, "scenario": s["group"], "label": s["label"], "origin": s["origin"], "synthetic": False, "collection": collection, "failure": result["failure"]})
    elif result["status"] != "PASSED":
        raise SystemExit(f"{key} was not run: {result}")
for (label, status), n in sorted(outcome.items()):
    print(f"{label:20} {status:10} {n}")
kept = [r for r in map(json.loads, target.read_text().splitlines()) if r["collection"] != collection] if target.exists() else []
rows = sorted(kept + rows, key=lambda r: (r["collection"], r["id"]))
target.write_text("".join(json.dumps(r, sort_keys=True, ensure_ascii=False) + "\n" for r in rows))
print(f"{len(rows)} real failures are now in {target.name}")
