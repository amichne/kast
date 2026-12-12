---
type: Engineering Guide
title: "Codex host engineering rules"
description: "Defines host-owned transport arguments, executable admission, and bounded Codex process behavior."
resource: "repo://app-server/src/main/kotlin/io/github/amichne/kast/appserver/host"
tags: [kast, navigation]
timestamp: "2026-12-12T10:59:03Z"
source_revision: 2675dc7b4a4ea1725943d3c185590f4247ef7531
code_sources:
  - path: kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver/host/CliRemoteClientHost.kt
  - path: kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver/host/DesktopStdioHost.kt
  - path: kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver/host/admission/CodexHostExecutable.kt
  - path: kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver/host/admission/CodexHostInvocation.kt
x-slopsentral-claims: |
  claim host-modes "`CodexHostMode` distinguishes the remote CLI client from App Server over stdio."
    in kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver/host/AGENTS.md#scope
    pins symbol kotlin/apps/coordinator/src/main/kotlin/io/github/amichne/kast/appserver/host/admission/CodexHostInvocation.kt::CodexHostMode
---

# Codex Host Boundaries

## Scope

Keep role selection in this package. Follow the [coordinator guide](../../../../../../../../../AGENTS.md) for broker failures.

`CodexHostMode` distinguishes the remote CLI client from App Server over stdio.

- This package owns how a Codex client reaches the shared broker. Host selection must not create a second broker, tool catalog, or semantic execution path.
- `admission` refines raw executable and argument inputs before any process, socket, or stdio effect begins. Preserve admitted values as typed data; do not unwrap and re-parse them downstream.
- The CLI host owns its injected `--remote` transport. The App Server host owns its injected `--listen` transport. Reject caller-supplied transport overrides before adding either host-owned argument.
- Parse global and role argument segments independently. Unknown options, remote overrides, missing values, ambiguous roles, control characters, and size overflow are closed typed failures.
- Executable identity checks must fail closed on unavailable paths, recursive façade identity, I/O failure, or denied access.
- Stdio framing and process lifecycle remain bounded. Keep shutdown, interruption, upstream exit, and malformed-frame outcomes explicit; never write diagnostics to the App Server stdout protocol stream.
- Tests must cover successful role selection plus every failure that could transfer transport ownership, recurse into the façade, corrupt framing, or leak a process.

## Navigation

- [CodexHostInvocation.kt](admission/CodexHostInvocation.kt) - transport admission or host composition.
- [CodexHostExecutable.kt](admission/CodexHostExecutable.kt) - transport admission or host composition.
- [CliRemoteClientHost.kt](CliRemoteClientHost.kt) - transport admission or host composition.
- [DesktopStdioHost.kt](DesktopStdioHost.kt) - transport admission or host composition.
