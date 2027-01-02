---
type: Glossary
title: "Kast glossary"
description: "Read when you choose a word for a measurement, a claim or speculative work."
resource: "repo://guidance/glossary.md"
tags: [kast, guidance]
timestamp: "2026-12-31T23:59:00Z"
source_revision: 42eb5c822caaee94f9db6b8dcfa2168fa9152458
code_sources:
  - path: .spikes.toml
  - path: config/knowledge/spikes.py
  - path: experiments/evidence/claims.json
  - path: experiments/evidence/evidence.py
---

# Kast glossary

Add a term only when two concepts can be confused. Give the term, what it is, and what it is distinct from.

## Experiment and spike

Both compare two things. They serve different readers and carry a different burden of proof, so they share no name, directory or register.

| | Experiment | Spike |
| --- | --- | --- |
| Serves | The public | Us |
| Decides | What Kast can claim about the whole system: correct answers, better agents, less time, fewer tokens | Whether and how we build one feature |
| Must have | A plan from before the run, an answer key that is independent of Kast, and a range or an exact test | One question, two or more arms, and a command that gives the same results again |
| Its result is | A published claim on the website | A decision in an issue |
| Is in | `experiments/`, with its record in `experiments/evidence/` | `spikes/` in the directory of its domain, with its entry in `.spikes.toml` |
| Ends | When a newer run replaces its record | On its expiry, or when the decision is made |

A page of the website never cites a spike. When a spike shows something that the public should know, design an experiment for it.

## Terms

- **Experiment:** a planned comparison that supports a published claim. [Its rules](../experiments/AGENTS.md).
- **Published claim:** a sentence about Kast on the website that rests on a record. `claims.json` lists each one.
- **Record:** the newest result of one experiment, with one row for each unit.
- **Spike:** a small, replayable comparison that helps us decide on a feature, and that expires. [Its rules](spikes.md).
- **Guide claim:** a sentence in a guide or on a page that is pinned to source with `x-slopsentral-claims`. It states how the code is, and it needs no measurement.
