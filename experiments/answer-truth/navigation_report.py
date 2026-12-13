"""Regrade an entire Promptfoo export before making a paired comparison."""

import argparse
import hashlib
import json
import math
import sys
from collections import Counter
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path
from statistics import median

import navigation as nav
from review_placement import exact_mcnemar


@dataclass(frozen=True)
class Observation:
    sites: list[str]
    grade: nav.Grade
    meta: nav.Record


Pairs = dict[str, dict[str, Observation]]
FALLBACK = ("qualified", "kast:COMPLETION_UNPROVEN", "recipe:NO_DECLARATION")


TOKENS = ("input_tokens", "cached_input_tokens", "output_tokens")


def packet(prompt: str, candidates: list[str]) -> str:
    """Same format for both conditions. Never reveal the generator, verdict or expected answer."""
    return (
        prompt.rstrip() + "\nUse only the checked-out source files. "
        "This candidate list can be wrong or incomplete.\n" + json.dumps(candidates)
    )


def digest(text: str) -> str:
    return hashlib.sha256(text.encode()).hexdigest()


def pilot_tests() -> list[nav.Record]:
    """Pick five distinct names per group without looking at either provider's answers."""
    if nav.catalog_digest() != nav.DIGEST:
        raise ValueError("The pilot requires the original 200 cases")
    tests = nav.generate_tests()
    used = {t["vars"]["name"] for t in tests if t["description"].endswith(" smoke")}
    counts: Counter[str] = Counter()
    selected: list[nav.Record] = []
    for test in sorted(tests, key=lambda t: digest(t["vars"]["case_id"])):
        row = nav.target(test)
        if row["name"] in used or counts[row["stratum"]] == 5:
            continue
        counts[row["stratum"]] += 1
        used.add(row["name"])
        selected.append(test)
    if len(selected) != 20:
        raise ValueError("Incomplete agent pilot")
    return selected


def selection(sample: str) -> list[nav.Record]:
    if sample == "pilot":
        return pilot_tests()
    if sample == "smoke":
        return [t for t in nav.generate_tests() if t["description"].endswith(" smoke")]
    if sample == "full":
        return nav.generate_tests()
    raise ValueError("Unknown sample")


def load_evidence(path: Path) -> Pairs:
    document = json.loads(path.read_text())
    sample = {8: "smoke", 40: "pilot"}.get(len(document["results"]["results"]), "full")
    return read_pairs(document, sample, nav.truth.line_reader(nav.checkout()))


def validate_decision(meta: nav.Record, original: Observation, prompt: str) -> None:
    held = original.meta
    if (
        meta["evidence_run"] != held["run"]
        or meta["input_sha256"] != digest(packet(prompt, original.sites))
        or any(held.get(k) != meta.get(k) for k in ("evidence", "retrieval_ms", "kast_version"))
    ):
        raise ValueError("Agent did not receive the assigned evidence")
    if (
        any(type(meta[k]) is not int or meta[k] < 0 for k in (*TOKENS, "commands"))
        or meta["cached_input_tokens"] > meta["input_tokens"]
        or meta["input_tokens"] == 0
        or not math.isfinite(meta["decision_ms"])
        or meta["decision_ms"] < 0
    ):
        raise ValueError("Invalid usage or timing receipt")


def read_pairs(document: nav.Record, sample: str, line_text: nav.ReadLine, evidence: Pairs | None = None) -> Pairs:
    """Reject missing, extra and unpaired cases, including undelivered responses."""
    stats = document["results"]["stats"]
    if stats["errors"] != 0:
        raise ValueError(f"{stats['errors']} execution errors. Fix them and rerun the comparison.")
    expected = {t["vars"]["case_id"]: t["description"] for t in selection(sample)}
    (template,) = document["config"]["prompts"]
    pairs: Pairs = {key: {} for key in expected}
    versions: set[str] = set()
    models: set[tuple[str, str, str]] = set()
    mode = "agent" if evidence is not None else "retrieval"
    passes = 0
    for result in document["results"]["results"]:
        row = nav.target(result)
        key, arm = row["id"], result["provider"]["label"]
        if key not in pairs or arm not in nav.ARMS or arm in pairs[key]:
            raise ValueError(f"Unexpected or duplicate case {key} ({arm})")
        prompt = template
        for name, value in nav.variables(row).items():
            prompt = prompt.replace("{{" + name + "}}", str(value))
        if result["testCase"]["description"] != expected[key] or result["prompt"]["raw"] != prompt:
            raise ValueError(f"Unmatched task or prompt for {key}")
        response = result["response"]
        meta = response["metadata"]
        ms = meta["retrieval_ms"]
        if (
            response["cached"] is not False
            or meta["arm"] != arm
            or meta["run"] != document["evalId"]
            or meta["scope"] != nav.SCOPE
            or meta["catalog"] != nav.catalog_digest()
            or meta["revision"] != nav.REVISION
            or meta["mode"] != mode
            or type(ms) not in (float, int)
            or not math.isfinite(ms)
            or ms < 0
        ):
            raise ValueError(f"Invalid provenance for {key} ({arm})")
        if evidence is not None:
            validate_decision(meta, evidence[key][arm], prompt)
            models.add((meta["cli"], meta["model"], meta["effort"]))
        if arm == "kast":
            versions.add(meta["kast_version"])
            if meta["evidence"] not in ("compiler", *FALLBACK):
                raise ValueError("Unknown Kast result")
        elif meta["evidence"] != "source":
            raise ValueError("Expected a source observation")
        grade = nav.score(response["output"], row, line_text)
        if (
            result["success"] is not grade.exact
            or result["gradingResult"]["pass"] is not grade.exact
            or result["namedScores"]["exactSet"] != int(grade.exact)
        ):
            raise ValueError(f"Promptfoo and local grader disagree for {key} ({arm})")
        passes += grade.exact
        pairs[key][arm] = Observation(response["output"]["sites"], grade, meta)
    if any(len(pair) != 2 for pair in pairs.values()):
        raise ValueError("Incomplete pairs. Check the smoke, pilot or full selection.")
    if len(versions) != 1 or not all(versions):
        raise ValueError("Missing or mixed Kast versions")
    if (stats["successes"], stats["failures"]) != (passes, 2 * len(expected) - passes):
        raise ValueError("Promptfoo totals do not match regraded results")
    if evidence is not None:
        if len(models) != 1 or not all(next(iter(models))):
            raise ValueError("Missing or mixed model, effort or CLI version")
        return pairs
    for pair in pairs.values():
        if pair["kast"].meta["evidence"] in FALLBACK and pair["kast"].sites != pair["source"].sites:
            raise ValueError("Fallback differs from the source arm")
    return pairs


def arm_stats(rows: list[Observation]) -> nav.Record:
    count = sum(len(row.sites) for row in rows)
    extra = sum(len(row.grade.extra) for row in rows)
    missed = sum(len(row.grade.missing) for row in rows)
    correct = count - extra
    latency = sorted(row.meta["retrieval_ms"] for row in rows)
    result: nav.Record = {
        "exact": sum(row.grade.exact for row in rows),
        "raw_exact": sum(row.grade.raw_exact for row in rows),
        "covered_all": sum(not row.grade.missing for row in rows),
        "locations": count,
        "extra": extra,
        "missed": missed,
        "precision": correct / count if count else None,
        "recall": correct / (correct + missed) if correct + missed else None,
        "retrieval_ms": {
            "median": median(latency),
            "p95": latency[math.ceil(0.95 * len(rows)) - 1],
            "max": latency[-1],
        },
    }

    if rows[0].meta["mode"] == "agent":
        result["usage"] = {k: sum(row.meta[k] for row in rows) for k in (*TOKENS, "commands")}
        result["median_total_ms"] = median(row.meta["retrieval_ms"] + row.meta["decision_ms"] for row in rows)
    return result


def summarize(pairs: Pairs, evidence: Pairs | None = None) -> nav.Record:
    outcomes = {k: (p["source"].grade.exact, p["kast"].grade.exact) for k, p in pairs.items()}
    decisions = Counter(outcomes.values())
    # When the lists agree, differences in final answers cannot be credited to one generator.
    supplied = evidence if evidence is not None else pairs
    same = Counter(outcomes[k] for k in pairs if supplied[k]["source"].sites == supplied[k]["kast"].sites)
    gained, lost = decisions[False, True], decisions[True, False]
    kast = [pair["kast"] for pair in pairs.values()]
    result: nav.Record = {
        "pairs": len(pairs),
        "both": decisions[True, True],
        "neither": decisions[False, False],
        "kast_only": gained,
        "source_only": lost,
        "delta_pp": 100 * (gained - lost) / len(pairs),
        "mcnemar_two_sided": exact_mcnemar(gained, lost),
        "identical_lists": {"pairs": same.total(), "source_only": same[True, False], "kast_only": same[False, True]},
        "source": arm_stats([p["source"] for p in pairs.values()]),
        "kast": arm_stats(kast),
        "evidence": dict(Counter(o.meta["evidence"] for o in kast)),
    }
    if kast[0].meta["mode"] == "retrieval":
        result["wrong_complete"] = sum(o.meta["evidence"] == "compiler" and not o.grade.exact for o in kast)
    return result


def report(document: nav.Record, sample: str, evidence: Pairs | None = None) -> nav.Record:
    pairs = read_pairs(document, sample, nav.truth.line_reader(nav.checkout()), evidence)
    meta = next(iter(pairs.values()))["kast"].meta
    strata = {key: nav.catalog()[key]["stratum"] for key in pairs}
    return {
        "eval_id": document["evalId"],
        "revision": nav.REVISION,
        "scope": nav.SCOPE,
        "catalog": nav.catalog_digest(),
        "kast_version": meta["kast_version"],
        "mode": meta["mode"],
        **({k: meta[k] for k in ("model", "cli", "effort", "evidence_run")} if evidence is not None else {}),
        "sample": sample,
        "overall": summarize(pairs, evidence),
        "slowest_kast": [
            {"case": k, "ms": pairs[k]["kast"].meta["retrieval_ms"], "evidence": pairs[k]["kast"].meta["evidence"]}
            for k in sorted(pairs, key=lambda k: pairs[k]["kast"].meta["retrieval_ms"], reverse=True)[:5]
        ],
        "strata": {
            label: summarize({k: p for k, p in pairs.items() if strata[k] == label}, evidence)
            for label in sorted(set(strata.values()))
        },
    }


def question_sizes(results: list[nav.Record], encode: Callable[[list[str]], list[int]]) -> nav.Record:
    """Size the exact participant input, never the containing Promptfoo request or grader."""
    questions = [packet(r["prompt"]["raw"], r["response"]["output"]["sites"]) for r in results]
    sizes: dict[str, dict[str, int]] = {arm: {} for arm in nav.ARMS}
    for row, count in zip(results, encode(questions), strict=True):
        sizes[row["provider"]["label"]][row["vars"]["case_id"]] = count
    delta = [sizes["kast"][key] - count for key, count in sizes["source"].items()]
    return {
        "shorter": sum(v < 0 for v in delta),
        "same": delta.count(0),
        "longer": sum(v > 0 for v in delta),
        **{
            arm: {
                "total": sum(data.values()),
                "median": median(data.values()),
                "p95": sorted(data.values())[math.ceil(0.95 * len(data)) - 1],
            }
            for arm, data in sizes.items()
        },
    }


def o200k(questions: list[str]) -> list[int]:
    sys.path.insert(0, str(nav.ROOT.parent / "context-map"))
    from context_map import count_tokens

    counts = count_tokens(questions)
    if not isinstance(counts, list):
        raise ValueError("Tokenizer unavailable. Run npm ci --ignore-scripts --prefix ../context-map")
    return counts


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("results", type=Path, help="Promptfoo JSON export")
    samples = parser.add_mutually_exclusive_group()
    samples.add_argument("--smoke", action="store_const", dest="sample", const="smoke", help="Four smoke pairs")
    samples.add_argument("--pilot", action="store_const", dest="sample", const="pilot", help="Twenty pilot pairs")
    parser.set_defaults(sample="full")
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument(
        "--input-sizes", action="store_true", help="Tokenize both questions with the context-map encoder"
    )
    modes.add_argument("--evidence", type=Path, help="Original retrieval export, required for agent decisions")
    args = parser.parse_args()
    try:
        original = load_evidence(args.evidence) if args.evidence else None
        document = json.loads(args.results.read_text())
        summary = report(document, args.sample, original)
        if args.input_sizes:
            summary["question_tokens_o200k_base"] = question_sizes(document["results"]["results"], o200k)
        print(json.dumps(summary, indent=2, allow_nan=False))
    except (OSError, ValueError, TypeError, KeyError) as exc:
        parser.error(f"Cannot compare this run: {exc}")
