---
type: Engineering Guide
title: "Incremental baselines"
description: "Read before changing what a workspace baseline holds, or how one is produced from another."
resource: "repo://experiments/incremental-baseline"
tags: [kast, navigation]
timestamp: "2026-12-31T23:45:00Z"
source_revision: 299e1a09619929d0176aee7e7ebc9f229e4a80d6
code_sources:
  - path: experiments/incremental-baseline/lab.py
  - path: experiments/incremental-baseline/model.py
  - path: experiments/incremental-baseline/scenarios.py
  - path: fixtures/incremental-baseline/settings.gradle.kts
---

# Incremental baselines

This experiment measures which parts of a workspace baseline one change of a repository invalidates, and whether the answer stays correct.

## Decisions it supports

Measured on 2026-12-31 on Kast and KotlinPoet. Each duration is one trial, so read it as a direction.

- **Produce each baseline from nothing.** A production from the previous baseline took about a third of the time, but it keeps old files. After four in a row, the Kast baseline grew from 2,366 MB to 2,543 MB. A cold one had 2,369 MB.
- **Skip a production with a CI path filter.** A filter that misses a change stays correct: a consumer with the older baseline gave the answer of a cold start in each of 14 trials.
- **Two clean producers never give equal archives.** A registry can reuse a blob only when a producer copies it.
- **Reuse the Gradle model only for equal files.** In the trials before that rule, a changed file that the build reads gave a wrong answer.
- **Keep the index as one archive.** [Index shards](../index-shards/AGENTS.md) has the reason.

## How an answer is judged

- A trial compares the rows of a complete answer with the rows of a machine that started cold in the same checkout.
- `model.py trial` compares with rows that come from the sources of [its fixture](../../fixtures/incremental-baseline/settings.gradle.kts). It does not trust Kast for them.
- A refusal or a partial answer is safe. A complete answer without an expected row is `WRONG`.
- [scenarios.py](scenarios.py) holds a prediction for each change. Write it before the run.

## Run it

`machine` starts another machine on this one, in its own mount and process namespaces. It needs Linux, root and overlayfs. Give each trial its own machine.

```shell
export LAB=/path/on/a/large/disk
sudo -E ./setup preview kotlinpoet          # or a commit of main, or a directory with build-record.json
sudo -E ./run lab.py produce --subject kotlinpoet --out "$LAB/base"
sudo -E ./run lab.py trial --subject kotlinpoet --scenario docs --base "$LAB/base/layout" --out "$LAB/docs"
sudo -E ./run lab.py report "$LAB/docs/trial.json"
```
