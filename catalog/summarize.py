"""Require complete pairs and unchanged builds, then describe each lookup independently."""
import json
import hashlib
import math
import random
import statistics
import sys
from pathlib import Path

root = Path(__file__).resolve().parent
med = statistics.median

def nth(xs, p):
    return sorted(xs)[math.ceil(p * len(xs))-1]

def compare(field, pairs):
    left = [pair["A"][field] for pair in pairs]
    right = [pair["B"][field] for pair in pairs]
    deltas = [b - a for a, b in zip(left, right, strict=True)]
    rnd = random.Random(20261212)
    estimates = [med(rnd.choices(deltas, k=len(deltas))) for _ in range(10000)]
    return dict(n=len(deltas), a=med(left), b=med(right), a95=nth(left,.95), b95=nth(right,.95),
                change_pct=round(100*(med(right)/med(left)-1), 2) if med(left) else None,
                b_faster=sum(d < 0 for d in deltas), delta=med(deltas),
                interval=[nth(estimates, .025), nth(estimates, .975)],
                delta_a_first=med(d for d,p in zip(deltas,pairs) if p["A"]["slot"]==0),
                delta_b_first=med(d for d,p in zip(deltas,pairs) if p["B"]["slot"]==0))

def data(series):
    context = json.loads((series / "context.json").read_text())
    assert context["end"] > context["start"] and not context["pilot"] and not context["functional"]
    assert context["script"] == hashlib.sha256((root / "compare.py").read_bytes()).hexdigest()
    rows = [json.loads(line) for line in (series / "rows.jsonl").read_text().splitlines()]
    assert len(rows) == 298 and all(r["ok"] for r in rows)
    summary = dict(checks=len(rows), input=context["input"], commits=context["commits"],
                   order=context["order"], binaries=context["binaries"])
    for case, n in (("loader",20),("help",60),("peer",60)):
        picked = [r for r in rows if r["case"] == case]
        assert len(picked) == 2*(n+1)
        assert [r["pair"] for r in picked] == [p for p in range(-1,n) for _ in range(2)]
        pairs = [{r["arm"]:r for r in picked if r["pair"] == i} for i in range(n)]
        assert sum(p["A"]["slot"] for p in pairs) == n//2 and all(set(p) == {"A","B"} for p in pairs)
        fields = ["ns", "bytes", "allocations"] if case == "loader" else ["elapsed_ns", "cpu_us"]
        if case != "loader":
            assert len({(r["status"],r["stdout"],r["stderr"]) for r in picked}) == 1
        out = {field:compare(field,pairs) for field in fields}
        if case == "peer":
            assert all(r["exchange"] for r in picked)
        summary[case] = out
    return summary

results = {arg:data(root/arg) for arg in sys.argv[1:]}
assert len(results)>0
baseline = next(iter(results.values()))
assert all(r["commits"] == baseline["commits"] and r["input"] == baseline["input"] for r in results.values())
print(json.dumps(results, indent=1))
