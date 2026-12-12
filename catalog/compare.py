"""Count every invocation. No machine credentials or inherited environment in the peer."""
import hashlib
import json
import os
import queue
import re
import resource
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path

import websockets
from websockets.sync.server import unix_serve

study = Path(__file__).resolve().parent
build = study / sys.argv[1]
series = build / sys.argv[2]
reverse = sys.argv[3] == "reverse"
pilot = "--pilot" in sys.argv
functional = "--functional" in sys.argv
series.mkdir(mode=0o700)
digest = lambda path: hashlib.sha256(path.read_bytes()).hexdigest()
frozen = study.parent / "inputs/fixture-catalog.json"
assert digest(frozen) == "a48a01b1508a8a848f2f9e783e36d3dac60ca7125e1145a009727a5ba46343be"
catalog = json.loads(frozen.read_bytes())
help_args = ["query", "--help"]
peer_args = ["query", "--name", "head", "--json"]
help_text, = [item["text"] for item in catalog["help"] if item["arguments"] == help_args]
peer_text = json.dumps({"source": "scripted peer", "result": "π\n" + "abéc" * 512}, ensure_ascii=False)
reply = {"type": "completed", "coordinator": {"serviceGeneration": "local", "processId": os.getpid()},
         "output": peer_text, "exitCode": 0, "diagnostics": ["scripted diagnostic"]}
wire_reply = json.dumps(reply, ensure_ascii=False)
requests = queue.Queue()

def handle(ws):
    try:
        msg = ws.recv(timeout=5)
        assert isinstance(msg, str)
        assert ws.request.path == "/kast-public-invocation"
        requests.put(json.loads(msg))
        ws.send(wire_reply)
    except Exception as error:
        requests.put(repr(error))

def command(case, arm, index, pos, args, expect, diag="", status=0, bench=False):
    path = build / arm / ("measure" if bench else "kast")
    env = dict(environment)
    if bench:
        env.update(STUDY_INSTALL=str(installation), STUDY_HELP=str(series / "query-help"), GOMAXPROCS="1")
    row = dict(arm=arm, case=case, pair=index, slot=pos, arguments=args, warmup=index == -1)
    start_cpu = resource.getrusage(resource.RUSAGE_CHILDREN)
    start = time.perf_counter_ns()
    try:
        proc = subprocess.run([path, *args], env=env, cwd=work, stdin=subprocess.DEVNULL,
                              capture_output=True, timeout=15)
    except subprocess.TimeoutExpired as failure:
        row.update(timeout=True, elapsed_ns=time.perf_counter_ns() - start,
                   stdout=(failure.stdout or b"").decode(errors="replace"), stderr=(failure.stderr or b"").decode(errors="replace"))
        print(json.dumps(row), file=rows, flush=True)
        raise
    end = time.perf_counter_ns()
    cpu = resource.getrusage(resource.RUSAGE_CHILDREN)
    row.update(elapsed_ns=end - start, cpu_us=round((cpu.ru_utime - start_cpu.ru_utime + cpu.ru_stime - start_cpu.ru_stime) * 1e6),
               status=proc.returncode, stdout=proc.stdout.decode(), stderr=proc.stderr.decode())
    if bench:
        match = re.search(r"BenchmarkInstalledCatalog(?:-\d+)?\s+(\d+)\s+([\d.]+) ns/op\s+(\d+) B/op\s+(\d+) allocs/op", row["stdout"])
        if match:
            row.update(iterations=int(match[1]), ns=float(match[2]), bytes=int(match[3]), allocations=int(match[4]))
        ok = match and "PASS" in row["stdout"]
    else:
        ok = proc.stdout == expect.encode() and (proc.stderr != b"" if diag is None else proc.stderr == diag.encode())
    if case == "peer":
        observed = requests.get_nowait() if not requests.empty() else None
        row["exchange"] = observed == dict(version=1, directory=str(work), arguments=args, environment=env)
        if not row["exchange"]:
            row["unexpected"] = observed
        ok = ok and row["exchange"]
    row["ok"] = bool(ok and requests.empty() and status == proc.returncode and (not bench or proc.stderr == b""))
    print(json.dumps(row), file=rows, flush=True)
    assert row["ok"], (case, arm, index, proc.returncode, row["stderr"][:120], row["stdout"][:130])
    return proc.stdout, proc.stderr, proc.returncode

def paired(name, index, order):
    for pos, arm in enumerate(order):
        if name == "loader":
            command(name, arm, index, pos, ["-test.run=^$", "-test.bench=^BenchmarkInstalledCatalog$",
                                                   "-test.benchmem", "-test.benchtime=300ms"], "", bench=True)
        elif name == "help":
            command(name, arm, index, pos, help_args, help_text + "\n")
        else:
            command(name, arm, index, pos, peer_args, peer_text + "\n", "scripted diagnostic\n")

def verify():
    checks = [("additive", {**catalog, "future": {"enabled": True}}, 0),
              ("shape", {**catalog, "help": 1}, 9),
              ("incompatible", {**catalog, "invocationProtocol": 2, "exits": False}, 6),
              ("trailing", frozen.read_bytes() + b"!", 9),
              ("unreadable", {**catalog, "schemaVersion": "abc"}, 9),
              ("schema", {**catalog, "schemaVersion": 99}, 6)]
    for i, (label, doc, code) in enumerate(checks):
        source.write_bytes(doc if isinstance(doc, bytes) else json.dumps(doc).encode())
        pair = [command("probe-" + label, arm, i, pos, help_args, "" if code else help_text + "\n",
                        None if code else "", code) for pos, arm in enumerate("AB")]
        assert pair[0] == pair[1]
    source.write_bytes(frozen.read_bytes())

with tempfile.TemporaryDirectory(prefix="kct-", dir="/tmp") as d, (series / "rows.jsonl").open("x") as rows:
    work = Path(d)
    home = work / "home"
    installation = home / ".local/share/kast/installation"
    source = installation / "share/kast/frontend.json"
    socket = installation / catalog["socket"]
    socket.parent.mkdir(mode=0o700, parents=True)
    source.parent.mkdir(parents=True)
    environment = {"HOME": str(home), "PATH": "/usr/bin:/bin", "LANG": "C.UTF-8", "PWD": str(work)}
    (series / "query-help").write_text(help_text)
    info = dict(order="reverse" if reverse else "forward", pilot=pilot, functional=functional, start=time.time(), uname=os.uname()[:1] + os.uname()[2:],
                cpu=sorted(os.sched_getaffinity(0)), binaries={arm: {b: digest(build / arm / b) for b in ("kast", "measure")} for arm in ("A", "B")},
                input=digest(frozen), script=digest(Path(__file__)), commits=(build/"commits").read_text().splitlines(),
                websockets=websockets.__version__, python=sys.version, home=str(home), peer=reply)
    (series / "context.json").write_text(json.dumps(info, indent=1))
    verify()
    assert digest(source) == digest(frozen)
    with unix_serve(handle, str(socket), compression=None, close_timeout=1) as server:
        t = threading.Thread(target=server.serve_forever, daemon=True)
        t.start()
        try:
            for index in range(-1, -1 if functional else 1 if pilot else 20):
                order = "BA" if (index + int(reverse)) % 2 else "AB"
                paired("loader", index, order)
            for index in range(-1, 0 if functional else 2 if pilot else 60):
                order = "BA" if (index + int(reverse)) % 2 else "AB"
                for name in (("peer", "help") if index % 2 else ("help", "peer")):
                    paired(name, index, order if name == "help" else order[::-1])
            assert digest(source) == digest(frozen) and requests.empty()
        finally:
            server.shutdown()
            t.join(2)
            assert not t.is_alive()
    info.update(end=time.time())
    (series / "context.json").write_text(json.dumps(info, indent=1))
print(series, "complete")
