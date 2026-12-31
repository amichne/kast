---
type: Engineering Guide
title: "Agent evaluations"
description: "Keep evaluation protocols and observations separate from product fixtures."
resource: "repo://experiments"
tags: [kast, navigation]
timestamp: "2026-12-11T20:02:48Z"
source_revision: 18cfe0045f8e84899007a1d407219bcfc50972f6
code_sources:
  - path: experiments/natural-tasks/protocol.json
x-slopsentral-claims: |
  claim evaluation-guardrail "The natural-task protocol compares paired token use per task and uses verified completion as a guardrail."
    in experiments/AGENTS.md#scope
    pins key experiments/natural-tasks/protocol.json#/owner_decisions_applied/primary_measure
---

# Agent evaluations

## Scope

Keep evaluation protocols and observations separate from [product fixtures](../fixtures/AGENTS.md).

The natural-task protocol compares paired token use per task and uses verified completion as a guardrail.

Before you add a case or start an agent run, read [the evaluation corpus](answer-truth/corpus.md). It gives the admission rules.
For real repairs, read the [natural-task design](natural-tasks/README.md) and [protocol](natural-tasks/protocol.json). Check the episode runner against its [tests](natural-tasks/test_episode_runner.py).
Keep smoke results separate from analysis data.

## Measure the Host

[Host work](host-work/README.md) counts the work of a Host for a fixed command, and compares it with kept records.
Use `mise run host-work measure` for a performance change. It starts no agent, and it measures your checkout, so the next rule does not apply to it.

## Measure the first answer

[First answer](first-answer/README.md) measures the time from a fresh checkout to the first correct, complete answer.
It starts no agent. Its answer keys come from the Kotlin compiler.

## Measure a baseline

[Incremental baselines](incremental-baseline/README.md) shows which parts of a workspace baseline one change of a repository invalidates, and whether the answer stays correct.
[Index shards](index-shards/README.md) shows why the index stays one archive.

## Run on the latest main

Before every evaluation run, update to the latest `main` and install Kast from it. A result from an older
build is stale: do not report it as current. Record the `main` commit and `kast --version` with each result.
When a public page shows a figure of the run, [update its key](../docs/internal/documentation-structure.md#show-an-experiment-result) in the same change.
