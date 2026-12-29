"""Binary-safe adb operations. All remote shell scripts emit checked sentinels."""
import io
import pathlib
import subprocess
import sys
import tarfile
import uuid

adb, serial, package, action, local, *extra = sys.argv[1:]


def remote(script):
    marker = b"\nCOMPLETE_BRIDGE_OK\n"
    p = subprocess.run([adb, "-s", serial, "exec-out", "run-as", package,
                        "sh", "-c", script + "; rc=$?; if [ $rc -eq 0 ]; then printf \"\\nCOMPLETE_BRIDGE_OK\\n\"; else exit $rc; fi"],
                       stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                       timeout=60)
    if p.returncode or p.stderr or not p.stdout.endswith(marker):
        raise RuntimeError(f"remote failed ({p.returncode}): {p.stderr!r} {p.stdout[-1000:]!r}")
    return p.stdout[:-len(marker)]


def adb_checked(*arguments):
    p = subprocess.run([adb, "-s", serial, *arguments], stdin=subprocess.DEVNULL,
                       stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=60)
    if p.returncode:
        raise RuntimeError(f"adb {arguments!r} failed ({p.returncode}): {p.stdout!r} {p.stderr!r}")


def contents(blob):
    with tarfile.open(fileobj=io.BytesIO(blob), mode="r:") as t:
        return {m.name: (m.type, m.mode, t.extractfile(m).read() if m.isfile() else None)
                for m in t.getmembers()}


def validate_tar(data):
    if len(data) < 1024 or len(data) % 512:
        raise RuntimeError("Invalid tar length")
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:") as archive:
        for member in archive.getmembers():
            path = pathlib.PurePosixPath(member.name)
            if path.is_absolute() or ".." in path.parts or not path.parts or path.parts[0] != "shared_prefs":
                raise RuntimeError("Unsafe preferences archive path")
            if not (member.isfile() or member.isdir()):
                raise RuntimeError("Unexpected preferences entry type")


path = pathlib.Path(local)
if action == "backup":
    # A separate, checked existence response distinguishes absence from an adb error.
    state = remote("if [ -d shared_prefs ]; then printf present; elif [ ! -e shared_prefs ]; then printf absent; else exit 1; fi")
    if state == b"present":
        data = remote("tar -cf - shared_prefs")
        validate_tar(data)
        path.write_bytes(data)
    elif state != b"absent":
        raise RuntimeError(f"Invalid prefs state {state!r}")
    path.with_suffix(".state").write_text(state.decode(), encoding="ascii")
elif action == "restore":
    # Refuse mutation if pidof fails unexpectedly or the target is still alive.
    # Repeat this guard in the same shell as each destructive operation.
    stopped = f'pids=$(pidof {package}); status=$?; [ "$status" -eq 1 ] && [ -z "$pids" ]'
    remote(stopped)
    state = path.with_suffix(".state").read_text(encoding="ascii")
    if state == "present":
        data = path.read_bytes()
        validate_tar(data)
        token = uuid.uuid4().hex
        uploaded = f"/data/local/tmp/antisplit-prefs-{token}.tar"
        stage = f"complete-prefs-{token}"
        committed = False
        try:
            adb_checked("push", str(path.resolve()), uploaded)
            adb_checked("shell", "chmod", "0644", uploaded)
            # Extract and validate before touching the current preferences.
            remote(f"mkdir {stage} && tar -xf {uploaded} -C {stage}")
            staged = remote(f"cd {stage} && tar -cf - shared_prefs")
            validate_tar(staged)
            if contents(data) != contents(staged):
                raise RuntimeError("Staged preferences differ")
            remote(stopped + f" && {{ if [ -e shared_prefs ]; then mv shared_prefs {stage}/previous; fi; }}"
                   + f" && {{ mv {stage}/shared_prefs shared_prefs || {{ "
                   + f"if [ -d {stage}/previous ]; then mv {stage}/previous shared_prefs; fi; exit 1; }}; }}")
            restored = remote("tar -cf - shared_prefs")
            validate_tar(restored)
            if contents(data) != contents(restored):
                raise RuntimeError("Restored preferences differ")
            committed = True
        finally:
            # Never remove a failed staging area: it can contain recovery data.
            try:
                if committed:
                    remote(f"rm -rf {stage} && test ! -e {stage}")
                else:
                    print(f"Restore staging retained if present: {stage}", file=sys.stderr)
            finally:
                adb_checked("shell", f"rm -f {uploaded} && test ! -e {uploaded}")
    elif state == "absent":
        remote(stopped + " && rm -rf shared_prefs && test ! -e shared_prefs")
    else:
        raise RuntimeError("Invalid backup state")
elif action in ("pull", "cleanup"):
    remote_path = extra[0]
    # Host accepts only the harness's UUID scratch and fixed retained filename.
    import re
    match = re.fullmatch(r"(/data/(?:user/0|data)/" + re.escape(package) + r"/files/complete-merge-[0-9a-f-]{36})/representative\.apk", remote_path)
    if not match:
        raise RuntimeError("Unexpected scratch path")
    if action == "pull":
        data = remote(f"test -f {remote_path} && cat {remote_path}")
        if not data.startswith(b"PK\x03\x04"):
            raise RuntimeError("Output is not a ZIP")
        import zipfile
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            if z.testzip() is not None:
                raise RuntimeError("Output ZIP CRC failure")
        path.write_bytes(data)
    else:
        remote(f"rm -rf {match[1]} && test ! -e {match[1]}")
else:
    raise RuntimeError("Unknown action")
print(f"PASS bridge {action}")
