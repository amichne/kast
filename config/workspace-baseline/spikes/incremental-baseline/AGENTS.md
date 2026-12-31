---
type: Spike
title: "Incremental baselines"
description: "Read before you change how a workspace baseline is produced from an earlier one, or when a new one is necessary."
resource: "repo://config/workspace-baseline/spikes/incremental-baseline"
tags: [kast, spike]
timestamp: "2026-12-31T23:59:00Z"
source_revision: 42eb5c822caaee94f9db6b8dcfa2168fa9152458
code_sources:
  - path: config/workspace-baseline/spikes/incremental-baseline/lab.py
  - path: config/workspace-baseline/spikes/incremental-baseline/scenarios.py
---

# Incremental baselines

A repository changes more often than its baseline. This spike changes one input of KotlinPoet, starts one machine from the older baseline and one machine from nothing, and compares their complete answers.

## What it decides

Issue 2081. The findings are from 2026-12-31, from KotlinPoet and Kast. The larger rig that made them is in Git at `299e1a0`. Each duration is one trial.

- **An older baseline stays correct.** The answers were equal in each of 14 trials. Thus a CI path filter that misses a change costs time and no correctness.
- **Produce from nothing.** A production from the previous baseline took a third of the time and kept old files: after four, the Kast baseline had 2,543 MB, and a cold one had 2,369 MB.
- **Two clean producers never give equal archives.** A registry can reuse a part only when a producer copies it.

## Replay

`replay WORK [CHANGE...]` needs Linux, root and a work directory that supports overlayfs. The registered command uses the change `docs`; [scenarios.py](scenarios.py) has the others, each with its prediction from before the run. `KAST` selects the build. The default is the newest preview.

The results in `.spikes.toml` come from the larger rig, on the Kast build `8363b007c4`. The registered command has not reproduced them yet: Maven Central limited the downloads of each attempt. Replay with `--accept` before you rely on them, then remove this paragraph.

A refusal or a partial answer is safe. A complete answer that differs from the cold start is a defect.

## Continue when

A change to the parts of a baseline, or to how a machine selects them, could make an older baseline give a wrong answer. Add the change as a scenario, with its prediction.
