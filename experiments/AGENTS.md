---
type: Engineering Guide
title: "Experiments and evidence"
description: "Read before you run an experiment, replace its record, or state a result on the site."
resource: "repo://experiments"
tags: [kast, navigation, evidence]
timestamp: "2026-12-31T23:50:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: experiments/evidence/evidence.py
  - path: experiments/evidence/exact.py
  - path: experiments/evidence/rank_test.py
  - path: experiments/evidence/claims.json
  - path: experiments/answer-truth/tool_suites_run.py
x-slopsentral-claims: |
  claim newest-record-only "Each experiment has one record, the newest, and Git holds the older ones."
    in experiments/AGENTS.md#keep-one-record
    pins symbol experiments/evidence/evidence.py::accept
    pins symbol experiments/evidence/evidence.py::read_experiment
---

# Experiments and evidence

An [experiment](../guidance/glossary.md) supports a sentence that Kast states in public, so it needs a plan, an independent answer key and a computed range.
Work that only helps us decide on a feature is a [spike](../guidance/spikes.md). It has its own name, place and register, and the check refuses it here.

## Keep one record

Each experiment has one record, the newest, and Git holds the older ones.

- A record is `evidence/ID/experiment.json` and `evidence/ID/observations.tsv`. One row is one unit, so paired results share a row.
- [claims.json](evidence/claims.json) holds each sentence that the site states and the measures that must support it.
- [evidence.py](evidence/evidence.py) computes each number again from the rows. `mise run evidence check` fails when a page, a claim or an input differs. CI runs it for each change.
- A changed case file makes its record old. Run the experiment again. Do not edit the digest.
- Do not write a computed number in a file. Mark it on the page with `data-evidence`, then run `mise run evidence write`.

## Improve an experiment

Improve an existing experiment before you add one. An experiment without a claim fails the check.

1. Commit the hypothesis, the test and the number of units before the run. A measure without a plan is `described`: it gets a range and no p-value.
2. Admit a family of questions only when an agent with source tools can fail it. Exact McNemar needs at least 6 pairs that Kast wins and none that it loses for p < 0.05, two-sided. Discard the sessions that you used for this choice.
3. Take the answer key from the compiler or the class files, never from Kast.
4. Update to the latest `main` and install Kast from it. A record names the build and both commits.
5. Write the rows with the harness, then replace the record:

   ```shell
   mise run evidence accept agent-answers --observations ROWS.tsv --date 2027-01-31 \
     --kast VERSION --commit SHA --harness SHA --plan SHA
   ```

6. Compare the `run.json` of the harness with `method` and `limits` in the record, and correct them. A run with another `kast_delivery` has another cost.
   Read each value that changed, the bad ones too. When a claim fails, change the sentence on the site.

| Record | Program that writes the rows, in [answer-truth](answer-truth) unless it names another directory |
| --- | --- |
| `uses-accuracy` | `compiler_oracle.py report --observations`; the workflow Answer truth runs the questions each day |
| `lists-accuracy` | `closure_oracle.py report --observations` |
| `agent-answers` | `tool_suites_run.py run pairs`, then `tool_suites.py observations` |
| `first-answer` | `first_answer.py report --observations` in [first-answer](first-answer/AGENTS.md); the workflow First answer runs the trials on request |

`closure_oracle.py` asks one `boundary` question for each pair of modules that hold class files. The record of `lists-accuracy` has the 196 pairs of 15 modules of http4k.
A wider compilation adds modules, so move the class files of the others aside before the run. In such modules the key also counts a type that the compiler infers and no source line names. Kast is right to leave it out.

Each program states its inputs and commands in its own usage text. Agent sessions cost money: get a spending limit from the owner first.

## Read the statistics

- A range is exact and two-sided at 95 percent. It treats the units as a sample of units like them, so it says nothing about another kind of project.
- Trials that share no unit, such as machines, use the exact rank test of `planned-times`. It compares only equal machines, and the plan gives its limit of p.
- McNemar reads only the pairs in which the arms differ. Holm adjusts the planned tests of one experiment together.
- No wrong list in 673 answers still permits a rate below 0.6 percent. State the range with the count.

## Measure the Host

Use [host work](host-work/AGENTS.md) for a performance change. It counts work and starts no agent.
