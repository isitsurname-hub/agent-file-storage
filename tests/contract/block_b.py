"""Run in the disposable Compose project created by run.sh."""
from client import *
from hashlib import sha256
from base64 import urlsafe_b64decode
from contextlib import contextmanager


def login(client, user, register=False):
    client.call("csrf")
    if register:
        client.call("register", 201, user)
    client.call("login", 200, user)
    client.call("csrf")
    return client.call("workspace")["rootId"]


def folder(parent, name):
    return owner.call("mkdir", 201, {"name": name}, parent)["id"]


def issue(dest, mode="READ_WRITE", ttl=3600):
    grant = {"rootId": dest, "label": "client", "mode": mode, "ttlSeconds": ttl}
    value = owner.call("issue", 201, grant)
    client = Client()
    client.bearer = value["secret"]
    client.id = value["token"]["id"]
    canaries.append(client.bearer)
    digest = sha256(urlsafe_b64decode(client.bearer.split(".")[2] + "=")).hexdigest()
    assert sql(f"select encode(verifier,'hex') from api_token where id='{client.id}'") == digest
    canaries.append(digest)
    return client


def preview(source, dest):
    return owner.call("preview", 200, {"parentId": dest}, source)


def move(source, plan, status=200):
    return owner.call("move", status, {"previewId": plan["previewId"]}, source)


def key(node):
    return sql(f"select content_id from node where space_id='{space}' and id='{node}'")


def usage():
    return sql(f"""select used_bytes from workspace w where id='{space}' and used_bytes=
               (select coalesce(sum(byte_count),0) from content_object where space_id=w.id and retired_at is null)""")


def private(*cmd):
    return subprocess.check_output(dc + ["exec", "-T", "app", *cmd])


def path(k):
    return f"/private/objects/{k[:2]}/{k}.bin"


def match(node):
    return {"If-Match": node["etag"]}


def eventually(check, timeout=12):
    until = time.monotonic() + timeout
    while not check():
        assert time.monotonic() < until, "condition not observed"
        time.sleep(0.06)


owner, outsider = Client(), Client()
user, second = credentials("delta", 17), credentials("second", 20)
space = login(owner, user, True)
foreign = login(outsider, second, True)
left, right = folder(space, "data"), folder(space, "private")
inner = folder(left, "sub")
grant = {"rootId": space, "label": "root", "mode": "READ"}
owner.call("issue", 403, grant)
owner.call("issue", 400, dict(grant, rootId=left, ttlSeconds=604801))
outsider.call("issue", 404, dict(grant, rootId=left))
agent, reader, following = issue(left), issue(left, "READ"), issue(inner)
assert agent.call("agentRoot")["id"] == left
assert reader.call("agentStat", target=inner)["path"] == "sub"
assert reader.call("agentList", target=left)["items"][0]["id"] == inner
assert agent.call("agentMkdir", 201, {"name": "new"}, inner)["kind"] == "D"
reader.call("agentMkdir", 403, {"name": "no"}, left)
agent.call("agentMkdir", 404, {"name": "no"}, right)
for target in (space, right, foreign, str(uuid.uuid4())):
    assert reader.call("agentStat", 404, target=target) == {"code": "NOT_FOUND"}
    agent.call("agentList", 404, target=target)
agent.call("agentRoot", 403, headers={"Cookie": owner.cookie})
agent.call("agentRoot", 401, headers={"Authorization": "Bearer " + agent.bearer[:-1] + "!"})
for method, endpoint in [("DELETE", f"nodes/{inner}"), ("PATCH", f"nodes/{inner}"), ("POST", f"nodes/{inner}/move")]:
    conn = HTTPSConnection("localhost", 8443, context=tls)
    conn.request(method, "/api/agent/" + endpoint, headers={"Authorization": "Bearer " + agent.bearer})
    assert conn.getresponse().status == 403
    conn.close()
assert agent.call("agentStat", target=inner)["path"] == "sub"
tokens = owner.call("tokens", query={"limit": 1})
assert len(tokens["items"]) == 1 and len(owner.call("tokens", query=tokens["next"])["items"]) == 2
assert outsider.call("tokens")["items"] == []
outsider.call("revoke", 404, target=agent.id)
owner.call("tokens", 400, query={"beforeId": agent.id})
owner.call("history", 400, query={"beforeId": 1})
print("B scope, grants, verifier and channels OK")

empty = owner.call("createFile", 201, b"", left, {"name": "zero"})
assert owner.call("download", target=empty["id"]) == (b"", empty["etag"])
owner.call("deleteNode", 204, target=empty["id"])
body = bytes(range(256)) * 1025
node = agent.call("agentCreateFile", 201, body, inner, {"name": "file"})
file = node["id"]
assert usage() == str(len(body)) and private("cat", path(key(file))) == body
assert sql(f"select encode(sha256,'hex') from content_object where id='{key(file)}'") == sha256(body).hexdigest()
assert reader.call("agentDownload", target=file) == (body, node["etag"])
owner.call("createFile", 409, body, inner, {"name": "file"})
reader.call("agentCreateFile", 403, b"x", inner, {"name": "no"})
reader.call("agentReplace", 403, b"x", file, headers=match(node))
outsider.call("replace", 404, b"x", file, headers=match(node))
outsider.call("download", 404, target=file)
outsider.call("deleteNode", 404, target=file)
owner.call("deleteNode", 409, target=inner)
owner.call("replace", 428, b"x", file)
for tag in ["*", "W/" + node["etag"], node["etag"] + "," + node["etag"]]:
    owner.call("replace", 400, b"x", file, headers={"If-Match": tag})
updated = agent.call("agentReplace", 200, body, file, headers=match(node))
assert updated["revision"] == "2" and node["etag"] != updated["etag"]
owner.call("replace", 412, b"x", file, headers=match(node))
assert usage() == str(len(body))
print("B bytes, ETag and quota OK")

owner.call("preview", 409, {"parentId": inner}, left)
outsider.call("preview", 404, {"parentId": foreign}, inner)
owner.call("preview", 404, {"parentId": foreign}, inner)
deep = space
for i in range(15):
    deep = folder(deep, "deep")
owner.call("preview", 409, {"parentId": deep}, inner)
plan = preview(inner, right)
assert set(plan["lost"]) == {reader.id, agent.id} and plan["following"] == [following.id]
gained = issue(right)
stale = move(inner, plan, 409)
assert stale["preview"]["gained"] == [gained.id]
assert agent.call("agentStat", target=file)["path"] == "sub/file"
move(inner, plan, 409)
move(inner, stale["preview"])
agent.call("agentDownload", 404, target=file)
assert following.call("agentStat", target=file)["path"] == "file"
assert gained.call("agentDownload", target=file)[0] == body
move(inner, preview(inner, left))
assert sql(f"select generation from workspace where id='{space}'") == "2"
tmp = folder(space, "temporary")
closed = issue(tmp)
owner.call("deleteNode", 204, target=tmp)
folder(space, "temporary")
closed.call("agentRoot", 401)
expired = issue(left, ttl=1)
eventually(lambda: sql(f"select expires_at<=clock_timestamp() from api_token where id='{expired.id}'") == "t")
expired.call("agentRoot", 401)
owner.call("revoke", 204, target=reader.id)
owner.call("revoke", 204, target=reader.id)
reader.call("agentRoot", 401)
assert sql(f"select count(*) from audit_event where action='REVOKE' and token_id='{reader.id}'") == "1"
assert sql(f"select close_reason from api_token where id='{expired.id}'") == "EXPIRED"
assert sql(f"select close_reason from api_token where id='{closed.id}'") == "ROOT_GONE"
page = owner.call("history", query={"limit": 2})
later = owner.call("history", query=page["next"])
assert not {e["id"] for e in page["items"]}.intersection(e["id"] for e in later["items"])
assert all(c not in str(later) + str(tokens) for c in canaries)
active = int(sql(f"select count(*) from api_token where space_id='{space}' and closed_at is null"))
extra = [issue(left, "READ", 604800) for _ in range(10 - active)]
owner.call("issue", 409, dict(grant, rootId=left))
for client in extra:
    owner.call("revoke", 204, target=client.id)
print("B move, generation, expiry, token limit, root deletion and history OK")

import races
races.run(owner, user, agent, space, left, right, inner, updated, key, usage, issue, preview, move, folder, private, path,
          eventually)
assert all((name, success) in seen for name, (_, _, op) in operations.items()
           if op["x-block"] == "B" for success in [True, False]), {
    (name, success) for name, (_, _, op) in operations.items() if op["x-block"] == "B"
    for success in [True, False] if (name, success) not in seen}
print("B all operationIds covered")

import recovery
recovery.run(owner, user, agent, space, inner, file, key, path, private, eventually, login, issue)
logs = subprocess.check_output(dc + ["logs", "--no-color"], text=True)
assert all(value not in logs for value in canaries) and "$argon2id$" not in logs
print("B log canaries OK")
