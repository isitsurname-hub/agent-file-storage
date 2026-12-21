"""Deterministic barriers for K4–K7. Called from block_b.py."""
from client import *
from contextlib import contextmanager


@contextmanager
def shared_lock(space, waiters):
    with subprocess.Popen(dc + ["exec", "-T", "db", "psql", "-XqAt", "-U", "postgres", "-d", "environment_test"],
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True) as locker:
        locker.stdin.write(f"begin; select id from workspace where id='{space}' for share;\n")
        locker.stdin.flush()
        assert locker.stdout.readline().strip() == space
        try:
            yield
            until = time.monotonic() + 1.8
            while sql("""select count(*) from pg_stat_activity where usename='storage_runtime'
                         and wait_event_type='Lock' and query like '%workspace%for update%'""") != str(waiters):
                assert time.monotonic() < until, "missing W waiters"
        finally:
            locker.communicate("commit;\n")


def race(space, calls, expected):
    with ThreadPoolExecutor(2) as pool:
        with shared_lock(space, 2):
            futures = [pool.submit(call) for call in calls]
        assert sorted(f.result() for f in futures) == expected


def partial(agent, dest, name):
    connection = HTTPSConnection("localhost", 8443, context=tls, timeout=16)
    connection.request("POST", f"/api/agent/folders/{dest}/files?name={name}", b"first",
                       {"Authorization": "Bearer " + agent.bearer, "Content-Type": "application/octet-stream",
                        "Content-Length": "9"})
    return connection


def finish(connection, status):
    connection.send(b"last")
    response = connection.getresponse()
    assert response.status == status, (response.status, status)
    response.read()
    connection.close()


def run(owner, user, agent, space, left, right, inner, node, key, usage, issue, preview, move, folder, private, path,
        eventually):
    file = node["id"]
    headers = {"If-Match": node["etag"]}
    race(space, [lambda x=x: owner.call("replace", (200, 412), x, file, headers=headers)
                 for x in [b"new", b"alt"]], [200, 412])
    value, tag = owner.call("download", target=file)
    assert tag != node["etag"] and value in [b"new", b"alt"] and usage() == "3"
    race(space, [lambda: agent.call("agentCreateFile", (201, 409), b"x", inner, {"name": "same"})] * 2,
         [201, 409])
    assert usage() == "4"
    sql(f"update workspace set quota_bytes=5 where id='{space}'")
    race(space, [lambda x=x: owner.call("createFile", (201, 409), b"x", inner, {"name": x})
                 for x in ["first", "second"]], [201, 409])
    assert usage() == "5"
    sql(f"update workspace set quota_bytes=536870912 where id='{space}'")
    x, y = folder(space, "a"), folder(space, "b")
    first, second = preview(x, y), preview(y, x)
    race(space, [lambda: move(x, first, (200, 409)), lambda: move(y, second, (200, 409))], [200, 409])
    assert sql(f"select generation from workspace where id='{space}'") == "3"
    print("B C01, C02, C06, C07 two observed W waiters OK")

    # Wait for the process to own the uncommitted file descriptor, not just for TCP send.
    def staged():
        return b".bin" in private("ls", "-l", "/proc/1/fd")

    pending = partial(agent, inner, "roundtrip")
    eventually(staged)
    move(inner, preview(inner, right))
    move(inner, preview(inner, left))
    finish(pending, 409)
    transient = issue(left)
    pending = partial(transient, inner, "revoked")
    eventually(staged)
    owner.call("revoke", 204, target=transient.id)
    finish(pending, 401)
    transient = issue(left, ttl=3)
    pending = partial(transient, inner, "late")
    eventually(staged)
    eventually(lambda: sql(f"select expires_at<=clock_timestamp() from api_token where id='{transient.id}'") == "t")
    finish(pending, 401)
    assert usage() == "5"
    assert sql("select count(*) from node where name in ('late','roundtrip','revoked')") == "0"
    print("B C03–05 uncommitted descriptors, revoke, expiry, generation OK")

    # Session invalidation must also be checked after consuming the body.
    stale = HTTPSConnection("localhost", 8443, context=tls, timeout=16)
    stale.request("POST", f"/api/browser/folders/{inner}/files?name=stale", b"first", {
        "Origin": "https://localhost:8443", "Cookie": owner.cookie, "X-CSRF-TOKEN": owner.token,
        "Content-Type": "application/octet-stream", "Content-Length": "9"})
    eventually(staged)
    owner.call("logout", 204)
    finish(stale, 401)
    assert not sql("select id from node where name='stale'")
    owner.call("csrf")
    owner.call("login", 200, user)
    owner.call("csrf")

    # Two preparations consume the personal budget. Metadata remains available.
    first = partial(agent, inner, "cancel1")
    second = partial(agent, inner, "cancel2")
    eventually(lambda: private("ls", "-l", "/proc/1/fd").count(b".bin") >= 2)
    agent.call("agentCreateFile", 429, b"x", inner, {"name": "busy"})
    agent.call("agentList", target=inner)
    first.close()
    second.close()
    eventually(lambda: not staged())
    assert usage() == "5"
    print("B interrupted bodies and slot budget OK")

    original = key(file)
    sql("revoke insert(action) on audit_event from storage_runtime")
    owner.call("replace", 503, b"fail", file, headers={"If-Match": tag})
    owner.call("download", 503, target=file)
    sql("grant insert(action) on audit_event to storage_runtime")
    assert original == key(file) and usage() == "5" and owner.call("download", target=file)[0] == value
    assert private("cat", path(original)) == value
    sql("revoke update(used_bytes) on workspace from storage_runtime")
    owner.call("replace", 503, b"fail", file, headers={"If-Match": tag})
    sql("grant update(used_bytes) on workspace to storage_runtime")
    assert original == key(file) and usage() == "5"
    print("B C08, C12 mandatory audit and database failure rollback OK")

    # Fill the TCP window and leave this request admitted while deleting its logical node.
    large = b"0123456789abcdef" * (4 * 1024 * 1024)
    big = owner.call("createFile", 201, large, inner, {"name": "limit"})
    k = key(big["id"])
    live = issue(inner)
    connection = HTTPSConnection("localhost", 8443, context=tls, timeout=30)
    connection.request("GET", "/api/agent/files/" + big["id"] + "/content",
                       headers={"Authorization": "Bearer " + live.bearer})
    res = connection.getresponse()
    assert res.status == 200 and res.getheader("ETag") == big["etag"]
    assert sql(f"select outcome from audit_event where token_id='{live.id}' and action='DOWNLOAD'") == "ADMITTED"
    owner.call("revoke", 204, target=live.id)
    live.call("agentRoot", 401)
    owner.call("deleteNode", 204, target=big["id"])
    assert usage() == "5"
    # A later retired object disappearing proves a sweep ran while this reader was pinned.
    sentinel = owner.call("createFile", 201, b"s", inner, {"name": "sentinel"})
    other = key(sentinel["id"])
    owner.call("deleteNode", 204, target=sentinel["id"])
    eventually(lambda: sql(f"select count(*) from content_object where id='{other}'") == "0")
    assert private("stat", "-c", "%s", path(k)).strip() == b"67108864"
    assert res.read() == large
    connection.close()
    eventually(lambda: sql(f"select count(*) from content_object where id='{k}'") == "0")
    assert sql(f"""select transferred from audit_event where action='DOWNLOAD' and token_id='{live.id}'
                   and outcome='COMPLETED'""") == "67108864"
    oversized = HTTPSConnection("localhost", 8443, context=tls, timeout=10)
    oversized.request("POST", f"/api/agent/folders/{inner}/files?name=large", headers={
        "Authorization": "Bearer " + agent.bearer, "Content-Type": "application/octet-stream",
        "Content-Length": "67108865"})
    assert oversized.getresponse().status == 413
    oversized.close()
    print("B C11 64 MiB pin, retirement after completion, transfer after revoke OK")
