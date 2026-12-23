#!/usr/bin/env python3
import http.cookiejar, json, pathlib, sys, time, urllib.error, urllib.request

sys.path.insert(0, str(pathlib.Path(__file__).parent))
from check_account import DB, PG, USER, close_account, env, open_account, root, run, second_core, sql, started

CORE = "releaseguard-core-service-1"
UI = f"http://127.0.0.1:{env.get('UI_PORT', '3000')}"
COPY, EMPTY = "rg_persist_copy", "rg_persist_empty"
checks = failures = 0


def check(name, got, expected=True):
    global checks, failures
    checks += 1
    failures += got != expected
    print(f"PASS  {name}" if got == expected else f"FAIL  {name}: got {got!r}, expected {expected!r}", flush=True)


def snapshot(db=DB, where=None):
    tables = where or {t: "true" for t in sql("SELECT tablename FROM pg_tables WHERE schemaname='public' ORDER BY 1", db).split()}
    return dict(line.split("|", 1) for line in sql(" UNION ALL ".join(
        f"SELECT '{t}', count(*)||' '||md5(coalesce(string_agg(x::text, '|' ORDER BY x::text), '')) FROM {t} x WHERE {w}" for t, w in tables.items()), db).splitlines())


jar = http.cookiejar.CookieJar()
web = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))


def call(method, path, body=None):
    headers = {"Content-Type": "application/json"} | {"X-XSRF-TOKEN": c.value for c in jar if c.name == "XSRF-TOKEN"}
    try:
        r = web.open(urllib.request.Request(UI + "/api/v1" + path, json.dumps(body).encode() if body is not None else None, headers, method=method), timeout=20)
        text = r.read()
        return r.status, json.loads(text) if text else None
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()[:300]


def need(result):
    if result[0] >= 300:
        raise SystemExit(f"Refused: {result}")
    return result[1]


def healthy(container, seconds=90):
    for _ in range(seconds * 2):
        if run("docker", "inspect", "-f", "{{.State.Health.Status}}", container, ok=False).stdout.strip() == b"healthy":
            return True
        time.sleep(0.5)
    return False


def clean():
    run("docker", "rm", "-f", "rg-persist-copy", "rg-persist-empty", "rg-persist-tampered", ok=False)
    for db in (COPY, EMPTY):
        run("docker", "exec", PG, "dropdb", "-U", USER, "--if-exists", "--force", db, ok=False)


clean()
stamp = f"{int(time.time()):X}"
ws = user = None
others = "(SELECT id FROM workspaces WHERE slug NOT LIKE 'check-%')"
kept = {"workspaces": f"x.id IN {others}", "workspace_memberships": f"x.workspace_id IN {others}", "projects": f"x.workspace_id IN {others}",
        "requirements": f"x.project_id IN (SELECT id FROM projects WHERE workspace_id IN {others})"}
yours = snapshot(where=kept)
try:
    print("== Which database")
    check("Core is set to the real database", run("docker", "exec", CORE, "printenv", "POSTGRES_DB").stdout.decode().strip(), DB)
    check("and is connected to it now", int(sql(f"SELECT count(*) FROM pg_stat_activity WHERE datname='{DB}' AND client_addr IS NOT NULL")) > 0)
    volume = run("docker", "inspect", "-f", "{{range .Mounts}}{{.Type}} {{.Name}}{{end}}", PG).stdout.decode().strip()
    check(f"PostgreSQL keeps it on a named volume ({volume})", volume.startswith("volume releaseguard_"))
    check("No temporary test database is present", sql("SELECT count(*) FROM pg_database WHERE datname LIKE 'rg\\_%'"), "0")

    print("== Save records through the web address")
    email, password, ws, user = open_account()
    call("GET", "/auth/me")
    need(call("POST", "/auth/login", {"email": email, "password": password}))
    settings = need(call("GET", "/settings/workspace"))
    need(call("PATCH", "/settings/workspace", {"name": settings["name"], "timezone": "Asia/Kolkata", "runTimeoutMinutes": 12, "stepTimeoutSeconds": 21, "version": settings["version"]}))
    person = need(call("POST", f"/workspaces/{ws}/members", {"email": f"persist-{stamp.lower()}@releaseguard.example", "displayName": "Petra Persist", "role": "QA_LEAD"}))
    need(call("PATCH", f"/workspaces/{ws}/members/{person['id']}", {"role": "DEVELOPER"}))
    project = need(call("POST", "/projects", {"projectKey": f"P{stamp}", "name": f"Persistence shop {stamp}", "description": "Ünïcode ✓ and 'quotes'",
                   "initialEnvironment": {"name": "QA", "baseUrl": "http://buggyshop:3001", "allowedRoutePrefixes": ["/cart", "/checkout"]}}))
    text = {"title": "Coupon is applied once", "description": "As a customer, I want a coupon applied once so the total is right.", "priority": "HIGH", "tags": ["checkout"],
            "acceptanceCriteria": [{"description": "SAVE10 lowers the total by 10 percent."}, {"description": "A second use is refused."}]}
    requirement = need(call("POST", "/requirements", text | {"projectId": project["id"]}))
    need(call("PATCH", f"/requirements/{requirement['id']}", text | {"title": "Coupon is applied only once", "version": requirement["version"],
              "acceptanceCriteria": [{"key": c["key"], "description": c["description"]} for c in requirement["acceptanceCriteria"][1:]]}))
    read = lambda: {p: call("GET", p) for p in ("/settings/workspace", f"/workspaces/{ws}/members", "/projects", f"/projects/{project['id']}", f"/requirements/{requirement['id']}", f"/requirements/{requirement['id']}/versions")}
    answers = read()
    check("All six pages answer", [s for s, _ in answers.values()], [200] * 6)
    check("Workspace row", sql(f"SELECT timezone, run_timeout_minutes, step_timeout_seconds FROM workspaces WHERE id='{ws}'"), "Asia/Kolkata|12|21")
    check("User row, password stored only as Argon2id", sql(f"SELECT display_name, password_hash LIKE '$argon2id$%' FROM users WHERE id='{person['userId']}'"), "Petra Persist|t")
    check("Membership row", sql(f"SELECT role, status FROM workspace_memberships WHERE id='{person['id']}'"), "DEVELOPER|ACTIVE")
    check("Project row", sql(f"SELECT project_key, name, description FROM projects WHERE id='{project['id']}'"), f"P{stamp}|Persistence shop {stamp}|Ünïcode ✓ and 'quotes'")
    check("Requirement revisions and criteria", sql(f"SELECT count(DISTINCT v.id), count(c.*) FROM requirement_versions v JOIN acceptance_criteria c ON c.requirement_version_id=v.id WHERE v.requirement_id='{requirement['id']}'"), "2|3")
    before = snapshot()
    print("      rows:", ", ".join(f"{t} {v.split()[0]}" for t, v in before.items()))

    print("== Restart Core")
    run("docker", "restart", CORE)
    check("Core is healthy again", healthy(CORE))
    check("Every row of every table is unchanged", snapshot(), before)
    check("All pages answer exactly as before", read() == answers)
    check("All eight migrations are in place, none ran again", sql("SELECT string_agg(version||':'||success, ',' ORDER BY installed_rank) FROM flyway_schema_history"), "1:true,2:true,3:true,4:true,5:true,6:true,7:true,8:true")

    print("== Kill PostgreSQL without warning")
    run("docker", "kill", "-s", "KILL", PG)
    code = call("GET", "/projects")
    check("Users get a clear error meanwhile", code[0] == 503 and "DEPENDENCY_UNAVAILABLE" in code[1])
    run("docker", "start", PG)
    check("PostgreSQL is healthy again", healthy(PG))
    log = run("docker", "logs", "--since", "2m", PG)
    check("It repaired itself from its log", b"automatic recovery in progress" in log.stdout + log.stderr)
    check("Every row is unchanged", snapshot(), before)
    for _ in range(60):
        if call("GET", "/projects")[0] == 200:
            break
        time.sleep(0.5)
    check("Core reconnects by itself and answers as before", read() == answers)

    print("== Replace both containers")
    old = run("docker", "inspect", "-f", "{{.Id}}", PG).stdout
    run(str(root / "infra/compose.sh"), "--profile", "app", "up", "-d", "--force-recreate", "--no-deps", "--wait", "postgres", "core-service")
    check("They are new containers", run("docker", "inspect", "-f", "{{.Id}}", PG).stdout != old)
    check("Every row is unchanged", snapshot(), before)
    check("All pages answer exactly as before", read() == answers)

    print("== Back up, and restore into a throwaway copy")
    dump = run("docker", "exec", PG, "pg_dump", "-U", USER, "-Fc", DB).stdout
    run("docker", "exec", PG, "createdb", "-U", USER, COPY)
    run("docker", "exec", PG, "createdb", "-U", USER, EMPTY)
    run("docker", "exec", "-i", PG, "pg_restore", "-U", USER, "-d", COPY, "--exit-on-error", data=dump)
    check(f"The restored copy ({len(dump) // 1024} KB backup) has every row", snapshot(COPY), before)
    second_core("rg-persist-copy", COPY)
    second_core("rg-persist-empty", EMPTY)
    check("Core starts on the restored copy", started("rg-persist-copy"))
    check("and changes nothing in it", snapshot(COPY), before)
    check("Core starts on an empty database", started("rg-persist-empty"))
    check("and builds the same tables there", sorted(snapshot(EMPTY)), sorted(before))
    run("docker", "rm", "-f", "rg-persist-copy")
    sql("UPDATE flyway_schema_history SET checksum = checksum + 1 WHERE version = '2'", COPY)
    second_core("rg-persist-tampered", COPY)
    check("Core refuses to start when a migration does not match", started("rg-persist-tampered"), False)
    check("and says why", b"checksum mismatch" in run("docker", "logs", "rg-persist-tampered").stdout)
finally:
    if ws:
        close_account(ws)
    clean()
check("Your own workspace is exactly as it was", snapshot(where=kept), yours)
check("Nobody can open the workspace for checks", sql(f"SELECT count(*) FROM workspace_memberships WHERE workspace_id='{ws}' AND status='ACTIVE'"), "0")
print(f"\n{checks} checks, {failures} failed")
sys.exit(failures > 0)
