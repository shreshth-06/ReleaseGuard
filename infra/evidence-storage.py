import collections, json, sys, time, urllib.parse, urllib.request

bucket, mode, expected, hours = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4])
ROOT = f"http://127.0.0.1:8888/buckets/{bucket}/"
GRACE = hours * 3600


def walk(path=""):
    last = ""
    while True:
        url = f"{ROOT}{urllib.parse.quote(path)}?limit=1000&lastFileName={urllib.parse.quote(last)}"
        page = json.load(urllib.request.urlopen(urllib.request.Request(url, headers={"Accept": "application/json"}), timeout=30))
        for e in page.get("Entries") or []:
            name = path + e["FullPath"].rsplit("/", 1)[1]
            if e["Mode"] >> 31 & 1:
                yield from walk(name + "/")
            else:
                yield name, e["FileSize"], time.mktime(time.strptime(e["Mtime"][:19], "%Y-%m-%dT%H:%M:%S"))
        if not page.get("ShouldDisplayLoadMore"):
            return
        last = page["LastFileName"]


known = dict(line.split("\t", 1) for line in sys.stdin.read().splitlines())
groups, going, present = collections.defaultdict(lambda: [0, 0]), [], set()
for key, size, changed in walk():
    present.add(key)
    reason = known.get(key)
    if reason is None:
        reason = "NEW: not in the database yet" if time.time() - changed < GRACE else "UNKNOWN: not in the database"
    if reason.startswith(("UNKNOWN", "EXPIRED")):
        going.append(key)
    groups[reason][0] += 1
    groups[reason][1] += size
if present and not known:
    sys.exit("Refused: the database names no evidence at all, but the store has files. Is this the right database?")
for reason, (count, size) in sorted(groups.items()):
    print(f"{count:7} files {size / 1048576:9.2f} MB  {reason}")
missing = sum(1 for k in known if k not in present)
print(f"{missing:7} files that the database names are not in the store (they were removed, or the store was lost)")
folders = collections.Counter(k.split("/")[0] for k in going)
for folder, count in folders.most_common():
    print(f"        would go: {count} files of workspace {folder}")
if mode != "delete":
    print(f"REPORT {len(going)} files would be deleted. Nothing was changed.")
    sys.exit(0)
if len(going) != expected:
    sys.exit(f"The list changed from {expected} to {len(going)} files meanwhile. Nothing was deleted. Look at the report again.")
for key in going:
    urllib.request.urlopen(urllib.request.Request(ROOT + urllib.parse.quote(key), method="DELETE"), timeout=30)
    print("deleted", key)
print(f"DELETED {len(going)} files")
