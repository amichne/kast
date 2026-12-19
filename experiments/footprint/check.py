"""Check timing evidence independently of the driver before including a trial in a summary."""

import argparse
import gzip
import hashlib
import json
from pathlib import Path


def open_samples(data):
    # The archive stores plain JSON lines inside a single compressed stream.
    path = data / "samples.jsonl.gz"
    return gzip.open(path) if path.exists() else (data / "samples.jsonl").open("rb")


def check(directory):
    data = directory / "data"
    events = [
        json.loads(line) for line in (data / "events.jsonl").read_text().splitlines()
    ]
    result = {event["name"]: event for event in events}
    with open_samples(data) as stream:
        samples = [json.loads(line) for line in stream]
    evidence = json.loads((data / "evidence.json").read_text())
    failures = []

    def require(valid, reason):
        if not valid:
            failures.append(reason)

    require(
        all(all(code == 0 for code in event.get("exits", [])) for event in events),
        "nonzero exit",
    )
    if "shutdown" not in result:
        failures.append("unfinished trial")
        if "limits" in result and result["limits"]["vm"]["oom_kill"]:
            failures.append("guest OOM kill")
        return failures
    require(
        result["cold" if "guest" in result else "install"]["peak"]["pss"] > 0,
        "missing process sampling",
    )
    require(
        any(p["role"] == "host" for sample in samples for p in sample["processes"]),
        "missing Host",
    )
    if "stopped" in result:
        require(
            all(p["role"] != "host" for p in result["stopped"]["processes"]),
            "live Host after stop",
        )
    owned = [d for d in evidence["daemons"] if d.get("owner", "kast") == "kast"]
    developer = [d for d in evidence["daemons"] if d.get("owner") == "developer"]
    window = result.get("import-window", {}).get("minutes", 1)
    if developer:
        require(
            all(
                d["idle_ms"] == (["120000"] if "generated" in result else ["10800000"])
                for d in developer
            ),
            "unexpected developer timeout",
        )
    if "external-home" in result:
        require(not owned and developer, "unexpected external daemon ownership")
        # "developer" identifies a registry. An incompatible import JVM can start a separate
        # daemon there. Gradle's own Tooling API may stop that specific daemon on disconnect.
        initial = {
            p["pid"]
            for p in result["without-kast"]["processes"]
            if p["role"] == "gradle"
        }
        import_started = {
            p["pid"] for p in result["ready"]["processes"] if p["role"] == "gradle"
        } - initial
        require(
            not any(
                d["stop_when_idle"] and d["pid"] not in import_started
                for d in developer
            ),
            "stop request targeted an independent developer daemon",
        )
        if "locale" in result:
            require(
                len(developer) == 1 and developer[0]["builds"] == 5,
                "matching criteria did not reuse one daemon for all four builds and import",
            )
    elif "local-jars" in result and "upgraded" not in result:
        require(
            owned and all(d["idle_ms"] == [str(window * 60_000)] for d in owned),
            "unexpected Gradle idle time",
        )
    if "upgraded" in result:
        require(
            result["upgraded"]["revision"] == result["source"]["runner"],
            "wrong destination",
        )
        require(
            result["upgraded"]["version"] != result["source"]["version"], "same release"
        )
        require(result["old-ready"]["imports"] == 1, "no initial import")
        require(
            result["new-ready"]["configured"] == 1
            and any(
                project["generation"] == "upgraded"
                and "CURRENT" in project["reuse"]
                and project["import_success"] == 0
                for project in evidence["projects"]["containers"]
            )
            and not any(
                p["role"] == "gradle"
                for row in samples
                if row["name"] == "new-query"
                for p in row["processes"]
            ),
            "upgrade did not reuse model",
        )
    if "prepared" in result:
        report = (data / "reference.json").read_bytes()
        require(json.loads(report)["completeness"]["state"] == "COMPLETE", "incomplete reference")
        for name in ("edit", "fresh", "prepared", "restart", "after-invalidation"):
            require(
                result[name + "-report"]["sha256"]
                == hashlib.sha256(report).hexdigest(),
                name + " mismatch",
            )
        for name, counts in (
            ("ready", (1, 1)),
            ("after-edit", (1, 1)),
            ("reference", (2, 1)),
            ("imported", (2, 0)),
            ("after-restore", (2, 0)),
            ("after-restart", (2, 0)),
            ("reimported", (3, 1)),
            ("verified", (3, 1)),
        ):
            row = result[name]
            require(
                (row["configured"], row["imports"]) == counts,
                name + " unexpected configuration/import count",
            )
        for name in ("prepared", "restart"):
            require(
                not any(
                    p["role"] == "gradle"
                    for sample in samples
                    if sample["name"] == name
                    for p in sample["processes"]
                ),
                name + " started Gradle",
            )
        require(
            result["diagnostic-result"]["outcome"] == "COMPLETE",
            "incomplete diagnostics",
        )
        require(result["after-restore"]["current"] >= 1, "unproven current model")
        require(result["after-restart"]["current"] >= 2, "unproven restarted model")
        require(
            evidence["projects"]["producer-containers"][0]["indexed"] > 0,
            "no indexing observed",
        )
    if "idle-60" in result or "short-idle" in result:
        for minute in (1, 5, 6) if "short-idle" in result else (1, 5, 15, 30, 60):
            require(
                result[f"idle-{minute}"]["elapsed"] >= minute * 60 - 0.1,
                "early milestone",
            )
        require(
            not any(
                p["role"] in ("host", "watcher")
                for p in result["after-idle"]["processes"]
            ),
            "Host or watcher still present at the final idle milestone",
        )
        require(result["restored"]["configured"] == 1, "idle restart reconfigured")
        require(result["restored"]["current"] >= 1, "idle restart missed reuse")
        require(
            "EXIT_REQUESTED" in evidence["projects"]["containers"][0]["shutdown"],
            "no idle exit",
        )
    if (
        "local-jars" in result
        and owned
        and (
            "idle-60" in result
            or "build-logic" in result
            or "sustained" in result
            or "live" in result
            or "live-import-2" in result
            or "private-home" in result
            or "profile" in result
            or "guest" in result
            or "sustained-large" in result
        )
    ):
        imported = min(owned, key=lambda item: item["idle"][0] if item["idle"] else "z")
        require(bool(imported["expired"]), "initial import daemon did not time out")
        if "live-import-3" in result:
            require(
                not any(
                    p["role"] == "gradle" for p in result["before-third"]["processes"]
                ),
                "daemon did not expire after last model change",
            )
            require(
                len(owned) == 2 and sorted(d["builds"] for d in owned) == [1, 3],
                "expected a single daemon for the first three imports and another after expiry",
            )
            require(
                any(
                    p["pid"] == imported["pid"]
                    for p in result["source-only"]["processes"]
                ),
                "lost warm importer before the first Gradle change",
            )
        else:
            importer_ids = {d["pid"] for d in owned}
            require(
                not any(
                    p["role"] == "gradle" and p["pid"] in importer_ids
                    for sample in samples
                    if sample["name"] in ("edit", "reopen", "after-gc", "alongside")
                    for p in sample["processes"]
                ),
                "an import daemon ran during reuse",
            )
    if "live-import-2" in result:
        for index in range(1, 4 if window == 3 else 3):
            stage = result[f"live-import-{index}"]
            require(
                stage["configured"] == index + 1 and stage["imports"] == index + 1,
                f"missing live model import {index}",
            )
            require(f"new-module-{index}-match" in result, "missing new module")
        require(result["source-only"]["configured"] == 1, "source change reimported")
    if "build-logic" in result:
        if "compiler-native" in result:
            require(
                {e["role"] for e in events if e["name"] == "pre" and e["native"]}
                >= {"gradle", "kotlin"},
                "missing build JVM NMT data",
            )
        imported_by = {daemon["pid"] for daemon in owned}
        require(
            any(
                p["role"] == "kotlin" and p["parent"] in imported_by
                for sample in samples
                if sample["name"] == "cold"
                for p in sample["processes"]
            ),
            "missing Kotlin compilation in the importing daemon",
        )
        require(
            result["source-only"]["configured"] == result["ready"]["configured"] == 1
            and result["source-only"]["imports"] == 1,
            "build logic reimported after a source edit",
        )
        require("settled" in result, "missing post-stop observation")
        require(
            evidence["compiler"]
            and all(c["no_clients"] and c["shutdown"] for c in evidence["compiler"]),
            "compiler did not report shutdown after its client exited",
        )
        sample = result["idle-end" if "local-jars" in result else "settled"]
        require(
            all(p["role"] not in ("kotlin", "gradle") for p in sample["processes"]),
            "live import process",
        )
    if "private-home" in result:
        require(
            result["private-size"]["bytes"] > 0 and len(owned) == 1,
            "missing private Gradle",
        )
        require(
            result["source-only"]["configured"] == result["ready"]["configured"] == 1,
            "private reimported",
        )
    if "profile" in result:
        profiles = [e for e in events if e["name"] == "profile"]
        require(
            {"host", "coordinator"} <= {e["role"] for e in profiles},
            "missing recording",
        )
        require(all(e["direct"] for e in profiles), "missing native buffer statistics")
    if "generated" in result:
        require(
            result["after-restart"]["current"] >= 1
            and result["ready"]["configured"] == result["after-restart"]["configured"],
            "multiplatform reimported",
        )
        require(
            sum(e["name"].endswith("-match") for e in events) == 4,
            "missing multiplatform callers",
        )
        require(
            result["edit-report"]["sha256"] == result["restart-report"]["sha256"],
            "multiplatform report changed",
        )
    if "guest" in result:
        require(result["guest"]["swap_kib"] == 0, "unexpected guest swap")
        require(
            result["limits"]["memory_events"]["oom_kill"] == 0
            and result["limits"]["vm"]["oom_kill"] == 0,
            "memory exhaustion",
        )
        require(
            result["after-restart"]["current"] >= 1
            and result["after-restart"]["configured"]
            == result["build-verified"]["configured"],
            "offline restart reconfigured",
        )
        require(
            result["restart-report"]["sha256"] == result["guest"]["reference"],
            "offline reference mismatch",
        )
        require(
            sum(row["name"].startswith("warm-") for row in events) == 5,
            "missing offline repeat queries",
        )
    if "repository" in result:
        if "large-edit" in result:
            reference_hash = hashlib.sha256(
                (data / "reference.json").read_bytes()
            ).hexdigest()
            require(
                result["large-edit-report"]["sha256"]
                == result["large-restart-report"]["sha256"]
                == reference_hash,
                "changed repository impact after restart",
            )
            require(
                result["after-large-edit"]["imports"]
                == result["ready"]["imports"]
                == 1,
                "repository edit triggered Gradle",
            )
        require(
            result["restored"]["current"] >= 1
            and result["restored"]["imports"] == result["ready"]["imports"],
            "large project failed to restore",
        )
        require(
            sum(e["name"].endswith("-match") for e in events) == 53,
            "missing full repository queries",
        )
    if "initial-release" in result:
        hosts = set()
        for i in range(1, 11):
            opened = result[f"cycle-open-{i}"]
            closed = result[f"cycle-closed-{i}" if i < 10 else "stopped"]
            require(
                opened["configured"] == 1
                and opened["current"] >= i
                and opened["imports"] == 1,
                "cycle reimported",
            )
            require(
                result[f"restart-{i}-report"]["sha256"]
                == result["initial-edit-report"]["sha256"],
                "cycle result changed",
            )
            identities = {
                (p["pid"], p["start"])
                for p in opened["processes"]
                if p["role"] == "host"
            }
            require(
                len(identities) == 1 and not hosts.intersection(identities),
                "expected one new Host",
            )
            hosts.update(identities)
            require(
                all(p["role"] not in ("host", "watcher") for p in closed["processes"]),
                "child persisted after cycle",
            )
        require(
            not any(
                p["role"] == "gradle"
                for row in samples
                if row["name"].startswith("restart-")
                for p in row["processes"]
            ),
            "cycle restarted Gradle",
        )
    if "live-20" in result:
        require(
            sum(e["name"].startswith("query-") for e in events) == 400,
            "missing retained-heap queries",
        )
        require(
            sum(e["name"].endswith("-report") for e in events) == 101,
            "missing repeated changes",
        )
        require(result["reused"]["configured"] == 1, "retention trial imported again")
    if "without-kast" in result:
        for name in ("build-alone", "build-repeated", "alongside", "build-after-stop"):
            require(name + "-disk" in result, "unverified test " + name)
        require(result["alongside"]["exits"] == [0, 0], "paired command failed")
        require(
            len({e["sha256"] for e in events if e["name"].endswith("-report")}) == 1,
            "affected results changed",
        )
        require(
            result["ready"]["configured"] == result["source-only"]["configured"],
            "edited source reconfigured",
        )
        require(result["source-only"]["imports"] == 1, "unexpected import after edit")
        require(
            all(
                p["role"] not in ("host", "coordinator")
                for p in result["without-kast"]["processes"]
            ),
            "Kast already present in baseline",
        )
        before = {
            (p["pid"], p["start"])
            for p in result["without-kast"]["processes"]
            if p["role"] == "gradle"
        }
        after = {
            (p["pid"], p["start"])
            for p in result["after-build"]["processes"]
            if p["role"] == "gradle"
        }
        require(
            bool(before & after), "developer Gradle daemon not reused after shutdown"
        )
    if "sustained" in result:
        require(
            result["build-verified"]["configured"] == result["sustained"]["configured"],
            "soak reconfigured",
        )
        require(
            result["one-active"]["current"] >= 1,
            "missing current model after portable import",
        )
        projects = evidence["projects"]["containers"]
        require(
            len(projects) == 3 and all(p["import_success"] == 1 for p in projects),
            "unexpected worktree imports",
        )
        require(
            len([p for p in projects if p["indexed"] < 1000]) == 2,
            "new workspaces failed to reuse the prepared library indexes",
        )
        require(
            result["three-active"]["configured"] == result["stopped"]["configured"],
            "concurrent reads reconfigured",
        )
        for name, count in (("one-active", 1), ("two-active", 2), ("three-active", 3)):
            require(
                sum(p["role"] == "host" for p in result[name]["processes"]) == count,
                name,
            )
        require(
            len([e for e in events if e["name"].startswith("query-")]) == 100,
            "query count",
        )
        require(
            len(
                [
                    e
                    for e in events
                    if e["name"].startswith("edit-")
                    and e["name"].count("-") == 3
                    and e["name"].endswith("-report")
                ]
            )
            == 25,
            "edit count",
        )
    return failures


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directories", nargs="+", type=Path)
    failed = False
    for directory in parser.parse_args().directories:
        errors = check(directory)
        print(directory.name, errors or "OK")
        failed |= bool(errors)
    raise SystemExit(int(failed))
