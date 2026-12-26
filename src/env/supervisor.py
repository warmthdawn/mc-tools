"""Own one Java child per run. Console commands go through the owning process's stdin pipe."""

from __future__ import annotations

import contextlib
import json
import os
import re
import signal
import secrets
import subprocess
import sys
import time
import threading
import traceback
from pathlib import Path

from common import lock
from env import diagnostics, jvm
from common import (
    Problem,
    atomic,
    cache_root,
    canonical,
    fingerprint,
    read_json,
    require,
)

FINAL = {"stopped", "exited", "failed", "not_started", "orphaned"}
READY = re.compile(
    r"^(?:(?:\[[^\]]{1,64}\]\s*)?\[Server thread/INFO\](?:\s*\[[^\]]{1,150}\])?\s*:?\s*)?"
    r"Done \([0-9.,]+s\)! For help, type [\"']?help",
    re.I,
)
ANSI = re.compile(r"\x1b\[[0-9;]*[a-zA-Z]")
FAILURES = [
    ("eula_not_accepted", "you need to agree to the eula"),
    ("port_in_use", "failed to bind to port"),
    ("port_in_use", "address already in use"),
    ("world_in_use", "already locked"),
    ("unsupported_java", "unsupportedclassversionerror"),
    ("out_of_memory", "java.lang.outofmemoryerror"),
    ("server_crash", "encountered an unexpected exception"),
]


def directory(root):
    return cache_root() / "runs" / fingerprint(str(root.resolve()))


def snapshot(home, run_id=None):
    path = home / "state.json"
    state = read_json(path) if path.is_file() else {"status": "not_started"}
    require(not run_id or state.get("runId") == run_id, "wrong_run_id", current=state.get("runId"))
    if state["status"] not in FINAL and time.time() - path.stat().st_mtime > 8:
        state["status"] = "orphaned"
        if os.name == "posix" and state.get("pid"):
            try:
                os.kill(state["pid"], 0)
            except ProcessLookupError:
                state.update(status="failed", failure="supervisor_lost")
            except PermissionError:
                pass
    return state


def ready(folder):
    return bool(folder and (Path(folder)/"ready").is_file() and (Path(folder)/"game.sock").is_socket())


def summary(state):
    return dict(state, hostReady=bool(state.get("session") and state.get("status") in ("ready","starting")
                                      and ready(state["session"])))


def with_report(state, *, failed=True):
    row = summary(state)
    if "runId" in state:
        root = Path(state["directory"])
        try:
            row["diagnostic"] = diagnostics.report(root, directory(root)/state["runId"], failed=failed)
        except (OSError, Problem) as exc:
            row["diagnostic"] = {"complete": False, "issues": [{"code": "read_failed", "message": str(exc)}]}
    return row


def diagnose(root, opts):
    require(not (opts.local and opts.run_id), "local_has_no_run_id")
    home = directory(root)
    state = snapshot(home) if not opts.local else {}
    if opts.run_id and opts.run_id != state.get("runId"):
        require(re.fullmatch("[0-9a-f]{20}", opts.run_id), "invalid_run_id")
        saved = home / opts.run_id / "result.json"
        require(saved.is_file() and not saved.is_symlink(), "unknown_run_id")
        state = read_json(saved)["state"]
    rid = state.get("runId")
    require(rid or opts.local, "not_managed", hint="mcenv diagnose --local")
    box = home / rid if rid else None
    return {"directory": str(root), "runId": rid, "status": state.get("status"),
            "diagnostic": diagnostics.report(root, box, full=opts.full, select=opts.source,
                                             failed=state.get("status") == "failed")}


def publish(home, state):
    atomic(home / "state.json", canonical(state))


def classify(state, line):
    text = ANSI.sub("", line)
    message = text
    if text.lstrip().startswith("{"):
        try:
            record = json.loads(text)
            if isinstance(record, dict) and isinstance(record.get("message"), str):
                message = record["message"]
        except (ValueError, RecursionError):
            pass
    if state["status"] == "starting" and READY.match(message.strip()):
        state.update(status="ready", readyAt=time.time())
    for code, fragment in FAILURES:
        if fragment in message.lower() and not re.search(r"<[^>]+> ", message):
            state.setdefault("failure", code)
            break


def consume(box, proc, state):
    for path in list(box.glob("*.request"))[:32]:
        ack = path.with_suffix(".ack")
        try:
            data = read_json(path, 8192)
            line = data["line"]
            if (
                data["runId"] != state["runId"]
                or data["expires"] < time.time()
                or not isinstance(line, str)
                or re.search(r"[\r\n\x00]", line)
            ):
                result = "invalid_request"
            elif state["kind"] == "client":
                if line == "stop":
                    proc.terminate()
                    state["status"] = "stopping"
                    result = "sent"
                else:
                    result = "not_server"
            elif state["status"] != "ready" and line != "stop":
                result = "server_not_ready"
            else:
                proc.stdin.write((line + "\n").encode())
                proc.stdin.flush()
                if line == "stop":
                    state["status"] = "stopping"
                result = "sent"
        except (BrokenPipeError, OSError, Problem, KeyError, TypeError, ValueError):
            result = "console_unavailable"
        finally:
            path.unlink(missing_ok=True)
        atomic(ack, canonical({"result": result}))


def worker(data):
    from env import client
    os.umask(0o077)
    root = Path(data["root"])
    home = directory(root)
    box = home / data["runId"]
    is_client = data.get("java") is not None
    state = {
        "runId": data["runId"], "directory":str(root),
        "kind":"client" if is_client else "server",
        "status":"starting", "workerPid":os.getpid(), "startedAt":time.time(),
        "settings":data["settings"], "session":data.get("session"),
        "stdout":str(box/"stdout.log"), "stderr":str(box/"stderr.log"),
    }
    if data.get("server"):
        state["server"] = data["server"]
    proc = None
    secrets = [data["argv"][i+1] for i, v in enumerate(data["argv"][:-1])
               if is_client and v in ("--accessToken", "--uuid", "--clientId", "--xuid")]
    try:
        atomic(box/"before.json", canonical(diagnostics.snapshot(root)))
        with open(state["stdout"], "xb") as out, open(state["stderr"], "xb") as err:
            if is_client:
                proc = client.pipe_start(data["java"], data["argv"], root, stdout=out, stderr=err)
            else:
                proc = subprocess.Popen(data["argv"], cwd=root, stdin=subprocess.PIPE,
                                        stdout=out, stderr=err, env=jvm.clean_env())
        del data["argv"]
        state["pid"] = proc.pid
        if is_client and not state["session"]:
            state.update(status="ready", readiness="process", readyAt=time.time())
        publish(home, state)
        previous, heartbeat = dict(state), time.monotonic()
        with open(state["stdout"], "rb") as stream:
            pending = b""
            while True:
                done = proc.poll() is not None
                if not is_client:
                    # Keep only process state, never store a second copy of the console output.
                    chunk = stream.read() if done else stream.read(1024*1024)
                    if chunk or (done and pending):
                        lines = (pending+chunk).split(b"\n")
                        pending = b"" if done else lines.pop()[-65536:]
                        for line in lines:
                            classify(state, line.decode("utf-8","replace"))
                elif state["status"] == "starting" and ready(state["session"]):
                    state.update(status="ready", readiness="socket", readyAt=time.time())
                if done:
                    break
                consume(box, proc, state)
                if state != previous:
                    publish(home, state)
                    previous, heartbeat = dict(state), time.monotonic()
                elif time.monotonic() - heartbeat >= 2:
                    os.utime(home/"state.json")
                    heartbeat = time.monotonic()
                time.sleep(0.1)
        state["exitCode"] = proc.returncode
        if state["status"] == "stopping" and (proc.returncode == 0 or
            (is_client and proc.returncode in (-signal.SIGTERM, 128+signal.SIGTERM))):
            state["status"] = "stopped"
        elif proc.returncode != 0:
            state["status"] = "failed"
        elif "readyAt" in state:
            state["status"] = "exited"
        else:
            state.update(status="failed", failure=state.get("failure", "exited_before_ready"))
    except Exception as error:
        state.update(status="failed", failure="worker_error", error=type(error).__name__,
                     message=diagnostics.clean(traceback.format_exc(), secrets))
        if proc and proc.poll() is None:
            with contextlib.suppress(OSError):
                if is_client:
                    proc.terminate()
                else:
                    proc.stdin.write(b"stop\n")
                    proc.stdin.flush()
            # Never allow a second game to take the directory until this one has exited.
            state["status"] = "orphaned"
    finally:
        state["endedAt"] = time.time()
        if state["status"] != "orphaned":
            try:
                diagnostics.finish(root, box, state, secrets)
            except (OSError, Problem) as exc:
                state["diagnosticIssue"] = {"code": "snapshot_failed", "message": str(exc)}
        publish(home,state)


def spawn(root, argv, settings, server=None, session=None, java=None):
    root = root.resolve()
    home = directory(root)
    home.mkdir(mode=0o700, parents=True, exist_ok=True)
    state = snapshot(home)
    require(
        state["status"] in FINAL and state["status"] != "orphaned",
        "instance_busy",
        current=summary(state),
    )
    run_id = secrets.token_hex(10)
    (home / run_id).mkdir(mode=0o700)
    payload = {"runId": run_id, "root": str(root), "argv": argv, "settings": settings, "server":server, "java":java, "session":session}
    kwargs = (
        {"creationflags": subprocess.CREATE_NEW_PROCESS_GROUP | subprocess.CREATE_NO_WINDOW}
        if os.name == "nt"
        else {"start_new_session": True}
    )
    # Send argv privately; never save the command line in state or serialize it to the agent.
    env = jvm.clean_env()
    env["MCTOOLS_CACHE"] = str(cache_root())
    child = subprocess.Popen(
        [sys.executable, "-EBs", str(Path(__file__).resolve().parents[1]/"worker.py")],
        stdin=subprocess.PIPE,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        env=env,
        **kwargs,
    )
    child.stdin.write(canonical(payload))
    child.stdin.close()
    deadline = time.monotonic() + 8
    while time.monotonic() < deadline:
        current = snapshot(home)
        if current.get("runId") == run_id:
            threading.Thread(target=child.wait, daemon=True).start()
            return current
        require(child.poll() is None, "supervisor_start_failed")
        time.sleep(0.05)
    raise Problem("supervisor_start_timeout", runId=run_id)


def wait(home, run_id, timeout, stop=False):
    require(0 <= timeout <= 3600, "timeout_out_of_range")
    deadline = time.monotonic() + timeout
    while True:
        state = snapshot(home, run_id)
        if state["status"] in FINAL or (not stop and state["status"] == "ready"):
            return state
        if time.monotonic() >= deadline:
            raise Problem("process_timeout", current=with_report(state, failed=False))
        time.sleep(0.2)


def send(home, state, line):
    require(
        state["status"] == "ready" or (line == "stop" and state["status"] == "starting"),
        "server_not_ready",
        current=summary(state),
    )
    require(
        line.strip() and len(line.encode()) <= 4096 and not re.search(r"[\x00\r\n]", line),
        "invalid_console_command",
    )
    req = home / state["runId"] / (secrets.token_hex(8) + ".request")
    ack = req.with_suffix(".ack")
    atomic(req, canonical({"runId": state["runId"], "line": line, "expires": time.time() + 5}))
    end = time.monotonic() + 6
    try:
        while not ack.exists():
            if time.monotonic() > end:
                raise Problem("console_timeout")
            time.sleep(0.05)
        reply = read_json(ack)["result"]
        require(reply == "sent", reply)
    finally:
        ack.unlink(missing_ok=True)
        req.unlink(missing_ok=True)


def runs(include_all=False):
    rows = []
    for file in sorted((cache_root() / "runs").glob("*/state.json")):
        state = snapshot(file.parent)
        if include_all or state["status"] not in FINAL or state["status"]=="orphaned":
            rows.append(summary(state))
    return rows


def session(root, run_id):
    state = summary(snapshot(directory(root), run_id))
    require(state["hostReady"], "host_unavailable", current=state)
    return {k:state[k] for k in ("runId","session","directory","pid","kind")}


def stop(home, state, timeout):
    require(0 <= timeout <= 3600, "timeout_out_of_range")
    if state["status"] not in FINAL and state["status"] != "stopping":
        send(home, state, "stop")
    if state["status"] not in FINAL and timeout:
        return wait(home, state["runId"], timeout, stop=True)
    return snapshot(home, state["runId"])


def start(root, opts, argv, settings, server=None, session=None, java=None):
    home = directory(root)
    with lock(root):
        if opts.action == "restart":
            old = snapshot(home, opts.run_id)
            require(old.get("kind") == opts.op, "wrong_process_kind")
            require(opts.timeout > 0, "restart_requires_wait")
            stop(home, old, opts.timeout)
        state = spawn(root, argv, settings, server, session, java)
    if opts.wait:
        state = wait(home, state["runId"], opts.wait)
        if state["status"] != "ready":
            raise Problem(state.get("failure", "process_not_ready"), current=with_report(state))
    if state["status"] in ("failed", "orphaned"):
        raise Problem(state.get("failure", "process_failed"), current=with_report(state))
    return summary(state)


def manage(root, opts):
    home = directory(root)
    state = snapshot(home, opts.run_id)
    require(state.get("kind", opts.op) == opts.op, "wrong_process_kind", current=summary(state))
    if opts.action == "status":
        return with_report(state) if state["status"] in ("failed", "orphaned") else summary(state)
    require("runId" in state, "not_managed")
    if opts.action == "wait":
        state = wait(home, state["runId"], opts.timeout)
        if state["status"] != "ready":
            raise Problem(state.get("failure", "process_not_ready"), current=with_report(state))
    if opts.action == "command":
        require(opts.line.strip().lstrip("/").lower() != "stop", "use_server_stop")
        send(home, state, opts.line)
        return {"sent":True, "runId":state["runId"], "stdout":state["stdout"]}
    if opts.action == "stop":
        state = stop(home, state, opts.timeout)
    if state["status"] in ("failed", "orphaned"):
        raise Problem(state.get("failure", "process_failed"), current=with_report(state))
    return summary(state)
