---
type: Engineering Guide
title: "Control command dispatch"
description: "Start in Run before changing a command in the JVM parser."
resource: "repo://control-go/internal/frontend"
tags: [kast, navigation]
timestamp: "2026-12-12T10:59:03Z"
source_revision: 2675dc7b4a4ea1725943d3c185590f4247ef7531
code_sources:
  - path: control-go/internal/frontend/run.go
x-slopsentral-claims: |
  claim install-routing "The Go `installs` predicate requires an option immediately after `install` and at least one argument claimed by the installer, so `install skill` falls through."
    in control-go/internal/frontend/AGENTS.md#scope
    pins lines control-go/internal/frontend/run.go#L233-L236

  claim child-routing "For a command that neither Go nor the coordinator serves, `Run` selects a JVM child only when capture is available and the catalog selects both child execution and presentation."
    in control-go/internal/frontend/AGENTS.md#scope
    pins lines control-go/internal/frontend/run.go#L133-L142
---

# Control command dispatch

## Scope

Start in [Run](run.go) before changing a command in the [JVM parser](../../../kotlin/apps/management/AGENTS.md).

The Go `installs` predicate requires an option immediately after `install` and at least one argument claimed by the installer, so `install skill` falls through.
For a command that neither Go nor the coordinator serves, `Run` selects a JVM child only when capture is available and the catalog selects both child execution and presentation.

Check [argument classification](invocation.go) and [catalog admission](catalog.go) together. Preserve argv and the caller’s working directory. Cover terminal output and piped output separately.
[record.go](record.go) appends one JSON line for each command that reads or changes code, while `~/.local/state/kast/records` exists.
A recorded command runs as a child of the same executable. Never add a command that replaces or removes the installation to `recordedCommands`.

Use `mise run frontend` for Go checks and `mise run launcher` to exercise the staged product.
