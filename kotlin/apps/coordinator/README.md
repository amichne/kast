# Kast coordinator

The installed CLI, direct MCP, and tool RPC use the same coordinator. The
coordinator owns workspace preparation and keeps one binding per canonical
workspace root. The first request that needs preparation can start the
coordinator and the managed Host for that workspace. `kast workspace wait` uses the
same preparation path.

A binding keeps the Host process identity and its exact project. Each semantic
request gets its own workspace lease. IntelliJ owns semantic freshness, Gradle
import, and the project model. Requests that use issued authority, such as
retained results and mutation recovery, need the existing Host.

The coordinator uses a private installation socket at `state/run/c.sock`.
macOS starts the service through `launchd`. Linux uses the `systemd` user manager.
The service runs outside the caller's process group. An installation transition
blocks new requests before it asks the coordinator to stop. The transition
checks that the recorded process exits before replacement or removal.

The Codex plugin uses the same coordinator through direct MCP. Its
`SessionStart` hook supplies context. `kast install codex --mcp` installs the
integration.

## Daemon management

The owned Unix socket serves a versioned, bounded `/kast-management` WebSocket
route for passive coordinator status, workspace preparation, update admission,
and retirement. The client first verifies the published installation owner,
state epoch, service generation and service identity. The daemon rejects a
mismatched target or lifecycle fence before any effect.

The passive status reply includes the loaded release version, ready workspace roots,
and observed live connection count. The native management CLI reads these fields
with a deadline and checks the service generation against the readiness receipt.

### Update admission

The private update protocol prepares a candidate, observes its request, cancels a
seal, or commits it. Each reported upgrade blocker, such as workspace execution
or pending preparation, keeps the request pending. Repeated preparation retains
its request ID and may seal only after those owners are quiescent. Sealing shares
the admission mutex with new work and management mutations, so new work cannot
race the proof. Passive status remains available. Cancellation can reopen an
uncommitted seal; commit is idempotent and cannot reopen admission. Bounded outcome logs exclude paths, request IDs and candidate hashes. This is the
daemon admission contract; installer activation does not yet consume it.

Each control connection accepts one request. Management and runtime status share
the existing connection limit. Management requests and replies have a 16 KiB bound.
Lost replies report an unobserved outcome and are never retried automatically.
Protocol and coordinator failures retain their finite codes. Hosted queries use the provider's bounded semantic-read and workspace-readiness budget.

### Workspace preparation

The management route also owns workspace preparation operations. Preparation opens
only an exact canonical settings root through the selected IDEA lifecycle client.
Concurrent requests for that root share one server-generated request ID. Pending
operations poll the same native operation; status reads never open, import or
restart it. Host/request mismatches, regressing stages, deadlines and unavailable
IDEA installations remain finite rejections. Native trust and unsaved-document
gates still apply.

Preparation retains at most 256 operations for a daemon lifetime and rejects
excess roots without evicting completed evidence. Requests keep running when a
management client disconnects. Daemon shutdown settles pending records and leaves
IDEA projects open. Structured stage/outcome events exclude roots and payloads.
Completion records describe observed readiness; each semantic request still
requires fresh native admission. Installed semantic demand shares this operation
owner, waits within the canonical readiness budget, then checks the selected
application and project incarnation before sending one native request. The socket
client also requires the endpoint descriptor to match that prepared project.

A changed host rejects the current demand before semantic execution and invalidates
only the current root binding. Historical preparation records remain available;
a later demand can prepare a new incarnation. Transport failures never retry the
semantic operation. Cancelled waiters leave the shared preparation running.
Preparation blockers keep their finite cause and operation ID, marked as known
pre-execution failures.

### Changes and project closure

Apply and recovery use the same preparation owner before loading the immutable
hosted plan. The private local endpoint receives its canonical request without
an approval key, signature, token, or challenge exchange. The native owner still
checks exact workspace, plan, model, source, and durable attempt state before
effects. Workspace blockers retain their typed cause and operation identity.
Preparation retains its workspace-readiness budget.

### Service entry point

The semantic service runs `--internal-entrypoint=daemon --semantic`. macOS
submits it as a `launchd` job in the user's GUI domain. Linux uses a `systemd`
user unit, or a detached process when the user has no manager, as in most
containers. Any other daemon argument is rejected.

The private `share/kast/libexec/kast-service` entry point accepts only the two
installation lifecycle actions:

- `retire-semantic` stops the fenced semantic coordinator during an upgrade or
  removal.
- `disable` stops a managed headless Host when `KAST_MANAGED_HEADLESS_STATE` is
  set. Otherwise it stops the semantic coordinator.

Every other argument exits with status 64 and an `arguments` failure document.
`kast reset` removes launchd jobs and login agents that earlier releases
registered for the Codex App Server.

## Checks

```sh
./gradlew :app-server:test :cli:test :cli:nativeTest verifyKastArchitecture
./gradlew installedProductTest
```

The installed-product check uses a disposable home to verify the assembled
archive and public installer.
