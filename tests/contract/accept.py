"""Regression of block A through the deployed API."""
from client import *

alice, bob = credentials("ALIce", 15), credentials("bob", 128)
a, b = Client(), Client()
a.call("csrf", 403, headers={"Host": "invalid.local"})
a.call("csrf", 403, headers={"Origin": "https://elsewhere.test"})
a.call("register", 403, alice)
a.call("login", 403, alice)
a.call("current", 401)
a.call("workspace", 401)
a.call("csrf")
b.call("csrf")
a.call("register", 403, alice, headers={"Origin": "null"})
for length in [14, 129]:
    a.call("register", 400, credentials("invalid", length))
a.call("register", 400, {**alice, "owner": "forged"})
a.call("register", 400, {**alice, "login": 123})
sql("revoke insert(action) on audit_event from storage_runtime")
a.call("register", 503, alice)
assert sql("select count(*) from app_user") == "0"
sql("grant insert(action) on audit_event to storage_runtime")
with ThreadPoolExecutor(2) as pool:
    start = time.monotonic()
    results = [pool.submit(client.call, "register", (201, 409), dict(alice, login=login))
               for client, login in [(a, "ALICE"), (b, "alice")]]
    assert sorted(r.result() for r in results) == [201, 409]
    print("two concurrent Argon2id registrations ms", round((time.monotonic() - start) * 1000))
    print("app cgroup peak bytes after registration", subprocess.check_output(
        dc + ["exec", "-T", "app", "cat", "/sys/fs/cgroup/memory.peak"], text=True).strip())
a.call("current", 401)
b.call("register", 201, bob)
assert sql("""select count(*) from app_user u join workspace w on w.owner_id=u.id
              join node n on n.space_id=w.id and n.id=w.root_id and n.kind='D' and n.parent_id is null
              join audit_event a on a.space_id=w.id and a.action='REGISTER' and a.outcome='OK'
              where u.password_hash like '$argon2id$v=19$m=19456,t=2,p=1$%'""") == "2"
assert sql("select count(distinct split_part(password_hash,'$',5)) from app_user") == "2"
old = copy.copy(a)
assert a.call("login", 401, credentials("alice", 16)) == a.call("login", 401, credentials("unknown", 16))
assert a.call("login", 200, alice)["login"] == "alice"
assert old.cookie != a.cookie
old.call("current", 401)
a.call("logout", 403)
a.call("csrf")
a.call("register", 403, bob)
a.call("login", 403, bob)
a.call("logout", 403, headers={"X-CSRF-TOKEN": "invalid"})
assert a.call("current")["login"] == "alice"
b.call("login", 200, bob)
b.call("csrf")
space = a.call("workspace")
root = space["rootId"]
other = b.call("workspace")["rootId"]
assert root != other and space["usedBytes"] == "0" and space["quotaBytes"] == "536870912"
assert a.call("stat", target=root)["path"] == ""
assert a.call("list", target=root) == {"items": [], "next": None}
bearer = "Bearer " + secrets.token_hex(22)
canaries.append(bearer)
a.call("workspace", 403, headers={"Authorization": bearer})
for name, (_, _, op) in operations.items():
    if name.startswith("agent"):
        a.call(name, 403, target=root)
        Client().call(name, 401, target=root, headers={"Authorization": bearer})
print("auth, channel separation, rollback and root OK")

for op in ["list", "stat", "mkdir", "rename"]:
    body = {"name": "new"} if op in ["mkdir", "rename"] else None
    assert a.call(op, 404, body, other) == a.call(op, 404, body, str(uuid.uuid4()))
assert sql(f"select count(*) from audit_event where space_id='{root}' and object_id='{other}'") == "0"
a.call("rename", 403, {"name": "root"}, root)
for invalid in ["", ".", "..", "  \u00a0", "x/y", "x\\y", "x\u202e", "\0", "x\u0080", "a" * 121]:
    a.call("mkdir", 400, {"name": invalid}, root)
folder = a.call("mkdir", 201, {"name": "e\u0301"}, root)
assert folder["name"] == "é"
a.call("mkdir", 409, {"name": "é"}, root)
second = a.call("mkdir", 201, {"name": "É"}, root)
a.call("rename", 409, {"name": "é"}, second["id"])
assert a.call("rename", 200, {"name": "A '"}, second["id"])["name"] == "A '"
page = a.call("list", target=root, query={"limit": 1})
assert page["next"] == "A '"
assert a.call("list", target=root, query={"after": page["next"]}) == {"items": [folder], "next": None}
a.call("list", 400, target=root, query={"limit": 101})
parent = root
for level in range(16):
    parent = a.call("mkdir", 201, {"name": "x"}, parent)["id"]
assert a.call("stat", target=parent)["path"] == "/".join(["x"] * 16)
a.call("mkdir", 409, {"name": "too deep"}, parent)
sql("revoke insert(action) on audit_event from storage_runtime")
a.call("mkdir", 503, {"name": "rollback"}, root)
a.call("rename", 503, {"name": "rollback"}, folder["id"])
sql("grant insert(action) on audit_event to storage_runtime")
assert sql("select count(*) from node where name='rollback'") == "0"
assert a.call("stat", target=folder["id"])["node"] == folder
assert sql("select sum(generation) from workspace") == "0"
print("visibility, cursor, NFC, depth and rollback OK")

# Hold W until both HTTP requests are confirmed waiting in PostgreSQL.
with subprocess.Popen(dc + ["exec", "-T", "db", "psql", "-XqAt", "-U", "postgres", "-d", "environment_test"],
                      stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True) as locker:
    locker.stdin.write(f"begin; select id from workspace where id='{root}' for update;\n")
    locker.stdin.flush()
    assert locker.stdout.readline().strip() == root
    with ThreadPoolExecutor(2) as pool:
        race = [pool.submit(a.call, "mkdir", (201, 409), {"name": "race"}, root) for _ in range(2)]
        try:
            until = time.monotonic() + 1.8
            while sql("""select count(*) from pg_stat_activity where usename='storage_runtime'
                         and wait_event_type='Lock' and query like '%workspace%for update%'""") != "2":
                assert time.monotonic() < until, "missing lock wait"
        finally:
            locker.communicate("commit;\n")
        assert sorted(f.result() for f in race) == [201, 409]
assert sql("select count(*) from node where name='race'") == "1"
assert sql("""select count(*) from node n where not exists (select from audit_event a where a.space_id=n.space_id
              and a.object_id=n.id and a.outcome='OK' and a.action in ('MKDIR','REGISTER'))""") == "0"
print("observed two W waiters, single mutation OK")

# Metadata-only fixture in the disposable DB. No content endpoint or physical object.
file_id, content_id = str(uuid.uuid4()), str(uuid.uuid4())
sql(f"""begin;
insert into content_object(id,space_id,byte_count,sha256)
values('{content_id}','{root}',0,sha256(''::bytea));
insert into node(space_id,id,parent_id,kind,name,revision,content_id)
values('{root}','{file_id}','{root}','F','fixture',9223372036854775807,'{content_id}');
commit;""")
file = a.call("stat", target=file_id)["node"]
assert file["revision"] == "9223372036854775807" and file["bytes"] == "0"
assert content_id not in str(file)
a.call("mkdir", 409, {"name": "fixture"}, root)
a.call("mkdir", 409, {"name": "new"}, file_id)
moved = a.call("rename", 200, {"name": "🔏" * 120}, file_id)
assert moved["revision"] == file["revision"] and moved["etag"] == file["etag"]
sql(f"delete from node where id='{file_id}'; delete from content_object where id='{content_id}';")
sql(f"""insert into node(space_id,parent_id,kind,name)
        select '{other}','{other}','D','item'||i from generate_series(1,1999) i""")
b.call("mkdir", 201, {"name": "last"}, other)
assert b.call("mkdir", 409, {"name": "one more"}, other)["code"] == "NODE_LIMIT"
assert len(b.call("list", target=other)["items"]) == 50
assert len(b.call("list", target=other, query={"limit": 100})["items"]) == 100
print("file metadata, 64-bit revision, node and page thresholds OK")

saved = copy.copy(b)
b.call("logout", 204)
saved.call("current", 401)
b.call("csrf")
for _ in range(5):
    b.call("login", 401, credentials("unknown_two", 18))
b.call("login", 429, credentials("unknown_two", 18), headers={"X-Forwarded-For": "192.0.2.1"})
b.call("register", 201, credentials("third", 18))
b.call("register", 429, credentials("fourth", 18))
assert all((name, success) in seen for name, (_, _, op) in operations.items()
           if op["x-block"] == "A" for success in [True, False])
subprocess.run(dc + ["restart", "app"], check=True)
for _ in range(60):
    try:
        a.call("current", 401)
        break
    except (OSError, ConnectionError):
        time.sleep(0.5)
else:
    raise AssertionError("restart timeout")
a.call("csrf")
a.call("login", 200, alice)
assert a.call("workspace") == space
logs = subprocess.check_output(dc + ["logs", "--no-color"], text=True)
assert all(value not in logs for value in canaries)
assert "$argon2id$" not in logs
print("logout, rate limits, restart, log canaries and HTTP contract OK")

# Run the same image with accelerated timeouts. One session remains active.
subprocess.run(dc + ["stop", "app"], check=True)
timer = subprocess.check_output(dc + ["run", "-d", "--rm", "--no-deps", "--service-ports",
                                "-e", "SERVER_SERVLET_SESSION_TIMEOUT=1m",
                                "-e", "STORAGE_LIFETIME=75s", "app"], text=True).strip()
try:
    active, idle = Client(), Client()
    for _ in range(60):
        try:
            active.call("csrf")
            break
        except OSError:
            time.sleep(0.5)
    active.call("login", 200, alice)
    idle.call("csrf")
    idle.call("login", 200, bob)
    for _ in range(3):
        time.sleep(21)
        active.call("current")
    idle.call("current", 401)
    time.sleep(13)
    active.call("current", 401)
    print("idle and absolute expiry OK")
finally:
    subprocess.run(["docker", "stop", timer], check=True, stdout=subprocess.DEVNULL)
