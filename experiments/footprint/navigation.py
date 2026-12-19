"""Check the unchanged two-module fixture before and after portable index transfer."""

import json

CLASS = "fixture.preparedcheckout.ledger.Ledger"
FUNCTION = CLASS + ".record"
CALLERS = "callers/src/main/kotlin/fixture/preparedcheckout/callers/"


def query(trial, name, target, scope, *args):
    raw = trial.run(
        name, "kast", "query", "--name", target, "--in", scope, *args, "--json"
    )
    doc = json.loads(raw)
    body = doc.get("document", {})
    summary = body.get("original_evidence_summary", {})
    if (
        doc.get("type") != "COMPLETE"
        or body.get("status") != "COMPLETE"
        or summary.get("failure_count") != 0
        or summary.get("omission_count") != 0
    ):
        raise ValueError(name, "incomplete")
    return body["items"]


def verify(trial, ledger, prefix):
    (declaration,) = query(
        trial,
        prefix + "-declaration",
        "record",
        "ledger",
        "--fields",
        "name,signature,location",
    )
    if (
        declaration["signature"]["qualified_identity"] != FUNCTION
        or declaration["signature"]["value_parameters"] != ["kotlin/Long"]
        or declaration["location"]["file"] != ledger
        or declaration["location"]["name_offset"]
        != (trial.root / ledger).read_text().index("record(")
    ):
        raise ValueError("navigation")
    (callee,) = query(
        trial, prefix + "-callees", "keptDeposit", "callers", "--relation", "callees"
    )
    (edge,) = callee["connections"]
    if (
        edge["meaning"] != "CALLEES"
        or edge["source"]["qualified_identity"]
        != "fixture.preparedcheckout.callers.keptDeposit"
        or edge["target"]["qualified_identity"] != FUNCTION
        or not edge["target"]["compiler_evidence"]["identity"]
    ):
        raise ValueError("callee")

    # Authored expectations include imports and the JUnit test's constructor call. All fixture files are ASCII.
    kept, removed, test = (
        CALLERS + "Kept.kt",
        CALLERS + "Removed.kt",
        "ledger/src/test/kotlin/LedgerTest.kt",
    )
    for symbol, identity, expected in [
        ("record", FUNCTION, [(kept, 136), (removed, 139)]),
        (
            "Ledger",
            CLASS,
            [
                (kept, 81),
                (kept, 113),
                (removed, 81),
                (removed, 116),
                (test, 39),
                (test, 146),
            ],
        ),
    ]:
        items = query(
            trial,
            prefix + "-references-" + symbol,
            symbol,
            "ledger",
            "--relation",
            "references",
            "--output",
            "occurrences",
        )
        actual = []
        for item in items:
            use = item["occurrence"]
            occurrence = use["occurrence"]
            start = occurrence["range"]["start_inclusive"]
            if (
                use["target"]["qualified_identity"] != identity
                or not use["target"]["compiler_evidence"]["identity"]
                or use["provenance"] != "K2_AUTHORED_SOURCE"
                or occurrence["range"]["end_exclusive"] != start + len(symbol)
            ):
                raise ValueError(symbol, "reference identity")
            actual.append((occurrence["file"], start))
        if sorted(actual) != sorted(expected):
            raise ValueError(symbol, "reference locations", actual)
        trial.meter.record(
            "checked-references", phase=prefix, target=identity, locations=actual
        )
