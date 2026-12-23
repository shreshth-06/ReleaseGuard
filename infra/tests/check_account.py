#!/usr/bin/env python3
import os, pathlib, re, secrets, subprocess, sys, time, uuid

root = pathlib.Path(__file__).resolve().parents[2]
env = dict(l.split("=", 1) for l in (root / ".env").read_text().splitlines() if "=" in l and not l.startswith("#"))
env = {k: v.strip().strip("'\"") for k, v in env.items()}
os.environ["PATH"] += ":/Applications/Docker.app/Contents/Resources/bin"
DB, USER, PG = env["POSTGRES_DB"], env["POSTGRES_USER"], "releaseguard-postgres-1"


def run(*command, data=None, ok=True, **kw):
    r = subprocess.run(command, input=data, capture_output=True, **kw)
    if ok and r.returncode:
        raise SystemExit(f"{' '.join(command[:4])}...: {r.stderr.decode()[-600:]}")
    return r


def sql(query, db=DB):
    return run("docker", "exec", "-i", PG, "psql", "-X", "-v", "ON_ERROR_STOP=1", "-U", USER, "-d", db, "-Atq", data=query.encode()).stdout.decode().strip()


def second_core(name, db, password=None):
    e = {"POSTGRES_HOST": "postgres", "POSTGRES_DB": db, "POSTGRES_USER": USER, "POSTGRES_PASSWORD": env["POSTGRES_PASSWORD"], "REDIS_HOST": "redis",
         "REDIS_PASSWORD": env["REDIS_PASSWORD"], "KAFKA_BOOTSTRAP_SERVERS": "kafka:9092", "SPRING_PROFILES_ACTIVE": "local", "SPRING_DATA_REDIS_DATABASE": "5",
         "SPRING_KAFKA_LISTENER_AUTO_STARTUP": "false", "SESSION_COOKIE_SECURE": "false", "ADMIN_EMAIL": "admin@releaseguard.example",
         "ADMIN_PASSWORD": password or secrets.token_hex(16)}
    run("docker", "run", "-d", "--name", name, "--network", "releaseguard_data", "--memory", "1g", "--read-only", "--tmpfs", "/tmp",
        *[a for k in e for a in ("-e", k)], "releaseguard/core-service:0.1.0", env=os.environ | e)


def started(name, seconds=60):
    for _ in range(seconds * 2):
        if b"Started CoreServiceApplication" in run("docker", "logs", name).stdout:
            return True
        if run("docker", "inspect", "-f", "{{.State.Running}}", name).stdout.strip() == b"false":
            return False
        time.sleep(0.5)
    return None


def open_account():
    password, ws, user, name = secrets.token_hex(16), str(uuid.uuid4()), str(uuid.uuid4()), "rg-check-account"
    drop = lambda: (run("docker", "rm", "-f", name, ok=False), run("docker", "exec", PG, "dropdb", "-U", USER, "--if-exists", "--force", "rg_check_account", ok=False))
    drop()
    try:
        run("docker", "exec", PG, "createdb", "-U", USER, "rg_check_account")
        second_core(name, "rg_check_account", password)
        if not started(name):
            raise SystemExit("The throwaway Core did not start")
        for _ in range(20):
            hashed = sql("SELECT password_hash FROM users", "rg_check_account")
            if hashed:
                break
            time.sleep(0.5)
    finally:
        drop()
    if not re.fullmatch(r"\$argon2id\$[\w=,$+/-]+", hashed):
        raise SystemExit("No usable password hash")
    kept = sql("""SELECT u.id||' '||m.workspace_id||' '||u.email FROM users u JOIN workspace_memberships m ON m.user_id=u.id JOIN workspaces w ON w.id=m.workspace_id
        WHERE u.display_name='Automatic check' AND u.email LIKE 'check-%@releaseguard.example' AND w.slug LIKE 'check-%' ORDER BY u.created_at LIMIT 1""")
    if kept:
        user, ws, email = kept.split()
        sql(f"""BEGIN; UPDATE users SET password_hash='{hashed}', credential_version=credential_version+1, status='ACTIVE', updated_at=now() WHERE id='{user}';
            UPDATE workspace_memberships SET status='ACTIVE', updated_at=now() WHERE user_id='{user}' AND workspace_id='{ws}'; COMMIT;""")
        return email, password, ws, user
    email = f"check-{user[:8]}@releaseguard.example"
    sql(f"""BEGIN;
        INSERT INTO workspaces (id,name,slug,timezone,created_at,updated_at) VALUES ('{ws}','Automatic checks','check-{ws[:8]}','UTC',now(),now());
        INSERT INTO users (id,email,display_name,password_hash,status,created_at,updated_at) VALUES ('{user}','{email}','Automatic check','{hashed}','ACTIVE',now(),now());
        INSERT INTO workspace_memberships (id,workspace_id,user_id,role,status,created_at,updated_at) VALUES (gen_random_uuid(),'{ws}','{user}','ADMIN','ACTIVE',now(),now());
        COMMIT;""")
    return email, password, ws, user


def close_account(ws):
    ws = uuid.UUID(ws)
    sql(f"""BEGIN; UPDATE users SET status='DISABLED', updated_at=now() WHERE status<>'DISABLED' AND id IN (SELECT user_id FROM workspace_memberships WHERE workspace_id='{ws}')
        AND NOT EXISTS (SELECT 1 FROM workspace_memberships m WHERE m.user_id=users.id AND m.workspace_id<>'{ws}');
        UPDATE workspace_memberships SET status='REVOKED', updated_at=now() WHERE status='ACTIVE' AND workspace_id='{ws}'; COMMIT;""")


if __name__ == "__main__":
    if sys.argv[1] == "open":
        print(*open_account())
    else:
        close_account(sys.argv[2])
