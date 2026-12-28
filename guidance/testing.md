---
type: Engineering Guide
title: "Kast testing rules"
description: "Read before writing, changing or running tests."
resource: "repo://guidance/testing.md"
tags: [kast, guidance]
timestamp: "2026-12-16T18:40:00Z"
source_revision: 07f92a9ab7b43fcd52859af6ed4f4ad06e99b7d3
code_sources:
  - path: config/ci/semantic-fixture-tasks.txt
  - path: settings.gradle.kts
x-slopsentral-claims: |
  claim fixture-selection "Gradle excludes the tasks listed in `config/ci/semantic-fixture-tasks.txt` unless `KAST_SEMANTIC_FIXTURES=true`."
    in guidance/testing.md#rules
    pins lines settings.gradle.kts#L43-L58
    requires file config/ci/semantic-fixture-tasks.txt
---

# Testing

Read this guide before you write, change or run tests.

## Rules

- Gradle excludes the tasks listed in `config/ci/semantic-fixture-tasks.txt` unless `KAST_SEMANTIC_FIXTURES=true`. Enable them when you need semantic coverage evidence. Read [the switch guide](../.github/scripts/ci/README.md#temporary-semantic-fixture-switch) for scope and skipped evidence.
- Test one behavior at the [smallest sufficient boundary](../docs/development.md#test-one-behavior-at-a-time). Specify starting facts, allowed effects and an independent expected result. Use real production rules, domain types and existing runners. Keep pure contract and service cases independent of files, processes, sockets and clocks.
- Expand only for assertions requiring a private filesystem, real child binding, compiler fixture or explicitly authorized disposable OS/IDE composition. Scripted observations cannot prove native behavior.
- Inject observations at the narrowest effect boundary. Production owns decisions, provenance, failure mapping and effect order. Doubles must never supply domain success, substitute for ownership proof or fall through to real services. Require explicit scripted executors. Fail unexpected, excess or unconsumed expectations even if production catches the exception.
- Own mutable state per case. Pass configuration and environment explicitly. Create and clean up only owned temporary files. Use callbacks for adverse transitions and controlled time when required. Never synthesize timeouts with sleeps or races.
- Verify identities, qualifications, typed failures and protected state on rejection. Allow legitimate observation records. Distinguish product rejection from fixture failure.
- Retain focused tests and unique adapter coverage. Split coupled scenarios when touched. Move outcome assertions down. Prefer local helpers until consumers share an ownership rule. Avoid product test flags and new frameworks for dependency seams.
- Run focused selectors before affected consumers and required contract, architecture and documentation checks. Require assembly or native acceptance only where needed. Report commands, evidence, skips and unverified claims. Record unrelated findings separately.
- Run the cheapest check that can fail first: rebase, `mise run fast` and `mise run closed-flow`, focused tests, then a measurement. Leave the full suites to CI unless the change is in them. A late change then repeats only cheap checks.
- On a machine with 16 GB, run native fixture suites with at most `--max-workers=2`. Each worker starts an IDE, and a machine without free memory gives false failures.
- For a performance claim, measure counted work with [`mise run host-work measure`](../experiments/host-work/README.md). Give the reference steps before and after, and state whether the answer stayed the same.
