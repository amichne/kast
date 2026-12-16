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
        doc.get("type") != "complete"
        or body.get("status") != "complete"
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
        declaration["signature"]["qualifiedIdentity"] != FUNCTION
        or declaration["signature"]["valueParameters"] != ["kotlin/Long"]
        or declaration["location"]["file"] != ledger
        or declaration["location"]["nameOffset"]
        != (trial.root / ledger).read_text().index("record(")
    ):
        raise ValueError("navigation")
    (callee,) = query(
        trial, prefix + "-callees", "keptDeposit", "callers", "--relation", "callees"
    )
    (edge,) = callee["connections"]
    if (
        edge["meaning"] != "callees"
        or edge["source"]["qualifiedIdentity"]
        != "fixture.preparedcheckout.callers.keptDeposit"
        or edge["target"]["qualifiedIdentity"] != FUNCTION
        or not edge["target"]["compilerEvidence"]["identity"]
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
            start = occurrence["range"]["startInclusive"]
            if (
                use["target"]["qualifiedIdentity"] != identity
                or not use["target"]["compilerEvidence"]["identity"]
                or use["provenance"] != "k2-authored-source"
                or occurrence["range"]["endExclusive"] != start + len(symbol)
            ):
                raise ValueError(symbol, "reference identity")
            actual.append((occurrence["file"], start))
        if sorted(actual) != sorted(expected):
            raise ValueError(symbol, "reference locations", actual)
        trial.meter.record(
            "checked-references", phase=prefix, target=identity, locations=actual
        )
