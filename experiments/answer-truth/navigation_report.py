"""Regrade an entire Promptfoo export before making a paired comparison."""

import argparse
import hashlib
import json
import math
import subprocess
from collections import Counter
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path
from statistics import median
from typing import cast

import navigation as nav
import navigation_contract as contract
from review_placement import exact_mcnemar


@dataclass(frozen=True)
class Observation:
    sites: list[str]
    grade: nav.Grade
    meta: contract.Metadata

    @property
    def retrieval(self) -> contract.Retrieval:
        return self.meta.retrieval

    @property
    def usage(self) -> contract.Usage:
        if not isinstance(self.meta, contract.DecisionMeta):
            raise ValueError("Only a decision records model usage")
        return self.meta.usage


Pairs = dict[str, dict[str, Observation]]


TOKENS = ("input_tokens", "cached_input_tokens", "output_tokens")

# The decision arm that also states the completion verdict. It reuses the Kast arm's retrieved list.
VERDICT_ARM = contract.Arm.KAST_VERDICT
AGENT_ARMS = (*nav.ARMS, VERDICT_ARM)
# The statement names no tool, so a participant cannot learn a generator to run or ask for.
COMPLETE_STATEMENT = "A compiler-resolved search of this module reported this list as complete."


def packet(prompt: str, candidates: list[str], proven: bool = False) -> str:
    """Same format in every arm. Only a proven list in the verdict arm adds the fixed completion statement.

    Never reveal the generator or the expected answer.
    """
    statement = COMPLETE_STATEMENT + "\n" if proven else ""
    return (
        prompt.rstrip() + "\nUse only the checked-out source files. "
        "This candidate list can be wrong or incomplete.\n" + statement + json.dumps(candidates)
    )


def supplied(evidence: "Pairs", key: str, arm: str) -> "Observation":
    """The retrieval observation that a decision arm receives."""
    if arm not in AGENT_ARMS:
        raise ValueError(f"Unknown decision arm {arm}")
    return evidence[key][contract.Arm.KAST if arm == VERDICT_ARM else arm]


def proven(arm: str, observation: "Observation") -> bool:
    """The verdict arm states completion only for a complete compiler reply, never for a source fallback."""
    return arm == VERDICT_ARM and observation.retrieval.evidence is contract.Evidence.COMPILER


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
    cases = {result["vars"]["case_id"] for result in document["results"]["results"]}
    sample = {4: "smoke", 20: "pilot"}.get(len(cases), "full")  # By case, so a third arm does not change it.
    return read_pairs(document, sample, nav.truth.line_reader(nav.checkout()))


def validate_decision(meta: contract.DecisionMeta, original: Observation, prompt: str, arm: str) -> None:
    """The decoder has already checked the usage receipt. Check that it describes the held evidence."""
    held, given = original.retrieval, meta.retrieval
    if (
        meta.evidence_run != held.run
        or meta.input_sha256 != digest(packet(prompt, original.sites, proven(arm, original)))
        or (given.evidence, given.retrieval_ms, given.kast_version)
        != (held.evidence, held.retrieval_ms, held.kast_version)
    ):
        raise ValueError("Agent did not receive the assigned evidence")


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
    mode = contract.Mode.AGENT if evidence is not None else contract.Mode.RETRIEVAL
    labels = {result["provider"]["label"] for result in document["results"]["results"]}
    if evidence is not None:
        arms: tuple[str, ...] = AGENT_ARMS
    else:
        # A retrieval export holds the two original arms, or those two and the language-server arm.
        arms = nav.LSP_ARMS if contract.Arm.LSP in labels else nav.ARMS
    passes = 0
    for result in document["results"]["results"]:
        row = nav.target(result)
        key, arm = row["id"], result["provider"]["label"]
        if key not in pairs or arm not in arms or arm in pairs[key]:
            raise ValueError(f"Unexpected or duplicate case {key} ({arm})")
        prompt = template
        for name, value in nav.variables(row).items():
            prompt = prompt.replace("{{" + name + "}}", str(value))
        if result["testCase"]["description"] != expected[key] or result["prompt"]["raw"] != prompt:
            raise ValueError(f"Unmatched task or prompt for {key}")
        response = result["response"]
        try:
            meta = contract.decode_metadata(response["metadata"])
        except (KeyError, ValueError) as failure:
            raise ValueError(f"Invalid provenance for {key} ({arm}): {failure}") from failure
        given = meta.retrieval
        if (
            response["cached"] is not False
            or given.arm != arm
            or given.run != document["evalId"]
            or given.scope != nav.SCOPE
            or given.catalog != nav.catalog_digest()
            or given.revision != nav.REVISION
            or meta.mode is not mode
        ):
            raise ValueError(f"Invalid provenance for {key} ({arm})")
        if isinstance(meta, contract.DecisionMeta):
            validate_decision(meta, supplied(cast(Pairs, evidence), key, arm), prompt, arm)
            models.add((meta.usage.cli, meta.usage.model, meta.usage.effort))
        if given.kast_version is not None:
            versions.add(given.kast_version)
        grade = nav.score(response["output"], row, line_text, given.evidence.answered)
        if (
            result["success"] is not grade.exact
            or result["gradingResult"]["pass"] is not grade.exact
            or result["namedScores"]["exactSet"] != int(grade.exact)
        ):
            raise ValueError(f"Promptfoo and local grader disagree for {key} ({arm})")
        passes += grade.exact
        pairs[key][arm] = Observation(contract.Answer.decode(response["output"]).sites, grade, meta)
    if any(len(pair) != len(arms) for pair in pairs.values()):
        raise ValueError("Incomplete pairs. Check the smoke, pilot or full selection.")
    if len(versions) != 1 or not all(versions):
        raise ValueError("Missing or mixed Kast versions")
    servers = {p[contract.Arm.LSP].retrieval.lsp_version for p in pairs.values() if contract.Arm.LSP in p}
    if contract.Arm.LSP in arms and len(servers) != 1:
        raise ValueError("Mixed language-server versions")
    if (stats["successes"], stats["failures"]) != (passes, len(arms) * len(expected) - passes):
        raise ValueError("Promptfoo totals do not match regraded results")
    if evidence is not None:
        if len(models) != 1 or not all(next(iter(models))):
            raise ValueError("Missing or mixed model, effort or CLI version")
        return pairs
    for pair in pairs.values():
        if pair["kast"].retrieval.evidence.fallback and pair["kast"].sites != pair["source"].sites:
            raise ValueError("Fallback differs from the source arm")
    return pairs


def arm_stats(rows: list[Observation]) -> nav.Record:
    count = sum(len(row.sites) for row in rows)
    extra = sum(len(row.grade.extra) for row in rows)
    missed = sum(len(row.grade.missing) for row in rows)
    correct = count - extra
    latency = sorted(row.retrieval.retrieval_ms for row in rows)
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

    if rows[0].meta.mode is contract.Mode.AGENT:
        result["usage"] = {k: sum(getattr(row.usage, k) for row in rows) for k in (*TOKENS, "commands")}
        result["median_total_ms"] = median(row.retrieval.retrieval_ms + row.usage.decision_ms for row in rows)
    return result


def verdict_effect(pairs: Pairs, evidence: Pairs) -> nav.Record:
    """The completion statement's effect: the verdict arm against the blind arm that received the same list."""
    outcomes = {k: (p["kast"].grade.exact, p[VERDICT_ARM].grade.exact) for k, p in pairs.items()}
    decisions = Counter(outcomes.values())
    stated = {k for k in pairs if proven(VERDICT_ARM, evidence[k]["kast"])}
    # Without the statement both arms read byte-identical packets, so their disagreement is model variability.
    unstated = Counter(outcomes[k] for k in pairs if k not in stated)
    gained, lost = decisions[False, True], decisions[True, False]
    return {
        "pairs": len(pairs),
        "stated": len(stated),
        "both": decisions[True, True],
        "neither": decisions[False, False],
        "verdict_only": gained,
        "blind_only": lost,
        "delta_pp": 100 * (gained - lost) / len(pairs),
        "mcnemar_two_sided": exact_mcnemar(gained, lost),
        "same_packet": {
            "pairs": unstated.total(),
            "blind_only": unstated[True, False],
            "verdict_only": unstated[False, True],
        },
    }


def lsp_comparison(pairs: Pairs) -> nav.Record:
    """The language-server arm against Kast. A server list is never complete, so it has no wrong-complete count."""
    outcomes = Counter((p["kast"].grade.exact, p[contract.Arm.LSP].grade.exact) for p in pairs.values())
    gained, lost = outcomes[True, False], outcomes[False, True]
    lsp = [p[contract.Arm.LSP] for p in pairs.values()]
    return {
        "lsp_version": lsp[0].retrieval.lsp_version,
        "both": outcomes[True, True],
        "neither": outcomes[False, False],
        "kast_only": gained,
        "lsp_only": lost,
        "delta_pp": 100 * (gained - lost) / len(pairs),
        "mcnemar_two_sided": exact_mcnemar(gained, lost),
        "no_reply": sum(not row.retrieval.evidence.answered for row in lsp),
        "stats": arm_stats(lsp),
    }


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
        "evidence": dict(Counter(o.retrieval.evidence.value for o in kast)),
    }
    if kast[0].meta.mode is contract.Mode.RETRIEVAL:
        result["wrong_complete"] = sum(
            o.retrieval.evidence is contract.Evidence.COMPILER and not o.grade.exact for o in kast
        )
        if all(contract.Arm.LSP in p for p in pairs.values()):
            result[contract.Arm.LSP] = lsp_comparison(pairs)
    elif evidence is not None:
        result[VERDICT_ARM] = arm_stats([p[VERDICT_ARM] for p in pairs.values()])
        result["verdict_effect"] = verdict_effect(pairs, evidence)
    return result


def report(document: nav.Record, sample: str, evidence: Pairs | None = None) -> nav.Record:
    pairs = read_pairs(document, sample, nav.truth.line_reader(nav.checkout()), evidence)
    first = next(iter(pairs.values()))["kast"]
    meta = first.retrieval
    strata = {key: nav.catalog()[key]["stratum"] for key in pairs}
    return {
        "eval_id": document["evalId"],
        "revision": nav.REVISION,
        "scope": nav.SCOPE,
        "catalog": nav.catalog_digest(),
        "kast_version": meta.kast_version,
        "mode": first.meta.mode.value,
        **(
            {
                "model": first.usage.model,
                "cli": first.usage.cli,
                "effort": first.usage.effort,
                "evidence_run": cast(contract.DecisionMeta, first.meta).evidence_run,
            }
            if evidence is not None
            else {}
        ),
        "sample": sample,
        "overall": summarize(pairs, evidence),
        "slowest_kast": [
            {
                "case": k,
                "ms": pairs[k]["kast"].retrieval.retrieval_ms,
                "evidence": pairs[k]["kast"].retrieval.evidence.value,
            }
            for k in sorted(pairs, key=lambda k: pairs[k]["kast"].retrieval.retrieval_ms, reverse=True)[:5]
        ],
        "strata": {
            label: summarize({k: p for k, p in pairs.items() if strata[k] == label}, evidence)
            for label in sorted(set(strata.values()))
        },
    }


def question_sizes(results: list[nav.Record], encode: Callable[[list[str]], list[int]]) -> nav.Record:
    """Size the exact participant input, never the containing Promptfoo request or grader."""
    questions = [packet(r["prompt"]["raw"], r["response"]["output"]["sites"]) for r in results]
    labels = {row["provider"]["label"] for row in results}
    arms = nav.LSP_ARMS if contract.Arm.LSP in labels else nav.ARMS
    if not labels <= set(arms):
        raise ValueError(f"Unexpected arms {sorted(labels - set(arms))}")
    sizes: dict[str, dict[str, int]] = {arm: {} for arm in arms}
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


INSPECTION_CONTEXT = 5
FileLines = Callable[[str], list[str]]


def windows(sites: list[str], context: int, lines: FileLines) -> dict[str, list[tuple[int, int]]]:
    """Merged line ranges per file. Overlapping or adjacent windows are read once."""
    by_file: dict[str, list[int]] = {}
    for site in sites:
        path, line = site.rsplit(":", 1)
        by_file.setdefault(path, []).append(int(line))
    merged: dict[str, list[tuple[int, int]]] = {}
    for path in sorted(by_file):
        count = len(lines(path))
        ranges: list[tuple[int, int]] = []
        for line in sorted(by_file[path]):
            if not 0 < line <= count:
                raise ValueError(f"{path}:{line} is outside the file")
            start, end = max(1, line - context), min(count, line + context)
            if ranges and start <= ranges[-1][1] + 1:
                ranges[-1] = (ranges[-1][0], max(end, ranges[-1][1]))
            else:
                ranges.append((start, end))
        merged[path] = ranges
    return merged


def inspection_text(sites: list[str], context: int, lines: FileLines) -> str:
    """The source a reader opens to check each location: a path header and its window."""
    parts = []
    for path, ranges in windows(sites, context, lines).items():
        content = lines(path)
        for start, end in ranges:
            parts.append(f"{path}:{start}-{end}\n" + "\n".join(content[start - 1 : end]) + "\n")
    return "".join(parts)


def inspection_cost(
    pairs: Pairs, encode: Callable[[list[str]], list[int]], lines: FileLines, context: int = INSPECTION_CONTEXT
) -> nav.Record:
    """Tokens to read every presented location in context, against the floor for the oracle's own sites.

    This prices verification work that a candidate list creates. It excludes searches for missed
    calls, so a list that misses calls can cost less than the floor. Report it with the miss counts.
    """
    if context < 0:
        raise ValueError("Context lines cannot be negative")
    keys = sorted(pairs)
    roles = ("floor", *nav.ARMS)
    texts = []
    for key in keys:
        texts.append(inspection_text(list(nav.catalog()[key]["sites"]), context, lines))
        texts.extend(inspection_text(pairs[key][arm].sites, context, lines) for arm in nav.ARMS)
    counts = encode(texts)
    if len(counts) != len(texts):
        raise ValueError("The tokenizer returned a different number of counts")
    cost = {role: dict(zip(keys, counts[index :: len(roles)], strict=True)) for index, role in enumerate(roles)}

    def stats(values: dict[str, int]) -> nav.Record:
        ordered = sorted(values.values())
        return {"total": sum(ordered), "median": median(ordered), "p95": ordered[math.ceil(0.95 * len(ordered)) - 1]}

    delta = [cost["kast"][k] - cost["source"][k] for k in keys]
    strata: dict[str, list[str]] = {}
    for key in keys:
        strata.setdefault(nav.catalog()[key]["stratum"], []).append(key)
    return {
        "context_lines": context,
        "pairs": len(keys),
        **{role: stats(cost[role]) for role in roles},
        "excess_over_floor": {arm: sum(cost[arm].values()) - sum(cost["floor"].values()) for arm in nav.ARMS},
        "kast_cheaper": sum(v < 0 for v in delta),
        "same": delta.count(0),
        "kast_costlier": sum(v > 0 for v in delta),
        "strata": {
            label: {role: sum(cost[role][k] for k in members) for role in roles}
            for label, members in sorted(strata.items())
        },
    }


def file_lines(root: Path) -> FileLines:
    cache: dict[str, list[str]] = {}

    def read(path: str) -> list[str]:
        if path not in cache:
            cache[path] = (root / path).read_text(encoding="utf-8").splitlines()
        return cache[path]

    return read


TOKENIZER = Path(__file__).resolve().with_name("tokens.cjs")


def o200k(texts: list[str]) -> list[int]:
    """Count the o200k_base tokens of each text with the locked tokenizer beside this script."""
    try:
        counts = subprocess.run(
            ["node", str(TOKENIZER)],
            input=json.dumps(texts).encode(),
            capture_output=True,
            check=True,
            timeout=30,
        ).stdout.splitlines()
    except (OSError, subprocess.SubprocessError) as failure:
        raise ValueError("TOKENIZER_UNAVAILABLE: run npm ci --ignore-scripts in experiments/answer-truth") from failure
    if len(counts) != len(texts) or not all(count.isdigit() for count in counts):
        raise ValueError("TOKENIZER_UNAVAILABLE: run npm ci --ignore-scripts in experiments/answer-truth")
    return [int(count) for count in counts]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("results", type=Path, help="Promptfoo JSON export")
    samples = parser.add_mutually_exclusive_group()
    samples.add_argument("--smoke", action="store_const", dest="sample", const="smoke", help="Four smoke pairs")
    samples.add_argument("--pilot", action="store_const", dest="sample", const="pilot", help="Twenty pilot pairs")
    parser.set_defaults(sample="full")
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument(
        "--input-sizes", action="store_true", help="Tokenize both questions with the locked o200k_base tokenizer"
    )
    modes.add_argument("--evidence", type=Path, help="Original retrieval export, required for agent decisions")
    modes.add_argument(
        "--inspection-cost", action="store_true", help="Tokenize each presented location in its source context"
    )
    parser.add_argument(
        "--context-lines",
        type=int,
        default=INSPECTION_CONTEXT,
        help=f"Lines on each side of a location for --inspection-cost (default {INSPECTION_CONTEXT})",
    )
    args = parser.parse_args()
    try:
        original = load_evidence(args.evidence) if args.evidence else None
        document = json.loads(args.results.read_text())
        summary = report(document, args.sample, original)
        if args.input_sizes:
            summary["question_tokens_o200k_base"] = question_sizes(document["results"]["results"], o200k)
        if args.inspection_cost:
            if summary["mode"] != "retrieval":
                raise ValueError("Inspection cost applies to retrieval lists, not agent answers")
            pairs = read_pairs(document, args.sample, nav.truth.line_reader(nav.checkout()))
            summary["inspection_tokens_o200k_base"] = inspection_cost(
                pairs, o200k, file_lines(nav.checkout()), args.context_lines
            )
        print(json.dumps(summary, indent=2, allow_nan=False))
    except (OSError, ValueError, TypeError, KeyError) as exc:
        parser.error(f"Cannot compare this run: {exc}")
