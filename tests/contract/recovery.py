"""Destructive fault fixtures are scoped to random, disposable Compose projects."""
from client import *
from hashlib import sha256
import races


def command(*args, ok=True):
    result = subprocess.run(dc + list(args), stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=100)
    assert (result.returncode == 0) == ok, (args[:3], result.returncode)
    return result.stdout


def offline(*args):
    return command("run", "-T", "--no-deps", "--rm", "--entrypoint", "sh", "migrate", "-ec", *args)


def verify(ok):
    command("run", "-T", "--no-deps", "--rm", "app", "verify", ok=ok)


def start():
    command("up", "-d", "--no-deps", "app")
    for _ in range(100):
        try:
            Client().call("csrf")
            return
        except OSError:
            time.sleep(.4)
    raise AssertionError("startup failed")


def run(owner, user, agent, space, inner, file, key, path, private, eventually, login, issue):
    current = key(file)
    live = path(current)
    data = private("cat", live)
    verify(False)  # second process cannot acquire the lease
    active = races.partial(agent, inner, "crash")
    eventually(lambda: b".bin" in private("ls", "-l", "/proc/1/fd"))
    command("kill", "-s", "SIGKILL", "app")
    active.close()
    unknown = str(uuid.uuid4())
    sql(f"""insert into audit_event(space_id,op_id,actor,action,object_id,outcome)
            values('{space}','{unknown}','OWNER','DOWNLOAD','{file}','ADMITTED')""")
    # Collision in quarantine must preserve both files. Inject same-size damage first.
    orphan = str(uuid.uuid4())
    source, target = path(orphan), "/private/quarantine/" + orphan + ".bin"
    offline(f"""umask 077; printf original >{target}; printf orphan >{source}
        chown 10001:10001 {source} {target}; printf BAD >{live}""")
    verify(False)
    assert offline(f"cat {source}") == b"orphan"
    offline(f"printf '{data.decode()}' >{live}; mv {live} {live}.hold")
    verify(False)
    offline(f"ln -s {live}.hold {live}")
    verify(False)
    offline(f"unlink {live}; mv {live}.hold {live}; printf x >>/private/marker")
    verify(False)
    offline("truncate -s 36 /private/marker")
    sql(f"update workspace set used_bytes=used_bytes+1 where id='{space}'")
    verify(False)
    sql(f"update workspace set used_bytes=used_bytes-1 where id='{space}'")
    start()
    assert agent.call("agentDownload", target=file)[0] == data
    assert private("cat", target) == b"original"
    copies = private("ls", "/private/quarantine").decode().split()
    assert len(copies) >= 3
    assert b"orphan" in [private("cat", "/private/quarantine/" + p) for p in copies]
    assert sql(f"select count(*) from audit_event where op_id='{unknown}' and outcome='UNKNOWN'") == "1"
    assert sql("select count(*) from node where name='crash'") == "0"
    print("B C09–10 crash, corrupt/missing object, link, marker, quota, UNKNOWN and quarantine OK")

    # Simulate a real write failure by removing access to the private shards on this test mount.
    login(owner, user)
    before = key(file)
    command("exec", "-T", "-u", "0", "app", "chmod", "000", "/private/objects")
    try:
        owner.call("createFile", 503, b"fail", inner, {"name": "io"})
    finally:
        command("exec", "-T", "-u", "0", "app", "chmod", "750", "/private/objects")
    assert key(file) == before and not sql("select id from node where name='io'")
    owner.call("workspace", 503)
    command("stop", "app")
    backup = Path.cwd() / "cut"
    subprocess.run(["bash", "config/snapshot.sh", "backup", str(backup)], check=True)
    checksum = sha256((backup / "SHA256SUMS").read_bytes()).hexdigest()
    clone = "afsb" + secrets.token_hex(12)
    restored = [clone if x == project else x for x in dc]
    assert not subprocess.check_output(restored + ["ps", "-aq"])
    assert not subprocess.check_output(["docker", "volume", "ls", "-q", "--filter", "name=" + clone])

    def restore(mode, ok):
        result = subprocess.run(["bash", "config/snapshot.sh", mode, str(backup), checksum],
                                env=dict(os.environ, COMPOSE_PROJECT_NAME=clone))
        assert (result.returncode == 0) == ok

    original = dc[:]
    try:
        with (backup / "files.tar").open("ab") as archive:
            archive.write(b"x")
        restore("restore", False)
        with (backup / "files.tar").open("rb+") as archive:
            archive.truncate(archive.seek(0, 2) - 1)
        restore("restore", True)
        dc[:] = restored
        verify(False)  # persistent guard
        count = sql("select count(*) from audit_event where action='RESTORE'")
        assert int(count) > 0
        restore("resume", True)
        assert count == sql("select count(*) from audit_event where action='RESTORE'")
        assert sql("select count(*) from api_token where closed_at is null") == "0"
        Path("secrets/tls/restoring").unlink()
        start()
        agent.call("agentRoot", 401)
        assert login(owner, user) == space
        fresh = issue(inner)
        assert fresh.call("agentDownload", target=file)[0] == data
        owner.call("revoke", 204, target=fresh.id)
        fresh.call("agentRoot", 401)
        logs = command("logs", "--no-color").decode()
        assert all(value not in logs for value in canaries)
        print("B cut checksums, guarded restore, idempotent RESTORE, new token OK")
    finally:
        dc[:] = original
        subprocess.run(restored + ["down", "-v", "--remove-orphans"], check=True)
