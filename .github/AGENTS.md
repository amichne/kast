---
type: Engineering Guide
title: "GitHub workflows and CI checks"
description: "Keep workflow selection and runners here. Define reusable commands in CI tasks."
resource: "repo://.github"
tags: [kast, navigation]
timestamp: "2026-12-31T23:30:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: .github/workflows/docs.yml
x-slopsentral-claims: |
  claim documentation-job "The documentation job runs `mise run docs:contracts` before installing the Mintlify CLI."
    in .github/AGENTS.md#scope
    pins key .github/workflows/docs.yml#/jobs/validate/steps/4/run
    pins key .github/workflows/docs.yml#/jobs/validate/steps/5/run
---

# GitHub workflows and CI checks

## Scope

Keep workflow selection and runners here. Define reusable commands in [CI tasks](../config/ci/AGENTS.md).

The documentation job runs `mise run docs:contracts` before installing the Mintlify CLI.

Use the [CI guide](scripts/ci/AGENTS.md) to ship a commit or diagnose a failed run. Review [workflow command validation](scripts/ci/workflow_contract.py) when adding a task or hook.
Run `mise run fast` for local feedback and the selected workflow task for its own result.
