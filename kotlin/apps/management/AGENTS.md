---
type: Engineering Guide
title: "JVM management CLI engineering rules"
description: "Defines public command scope, installation ownership, guarded lifecycle transitions, and CLI guidance provisioning."
resource: "repo://distribution/cli"
tags: [kast, navigation]
timestamp: "2026-12-16T08:26:17Z"
source_revision: e808007f54cef62479f2c51f6e440ad2560ea678
code_sources:
  - path: kotlin/apps/management/build.gradle.kts
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/BuildCatalog.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/BuildSelection.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/ContainerStore.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/ForceDaemonRuntime.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/ForceInstallationReset.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/KastManagementMain.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/ManagementBuilds.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/ManagementCommand.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/ManagementStatus.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/NativeForceDaemonRuntime.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/PassiveApplicationHost.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/PublicInstallationReset.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/PublicQueryDispatch.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/SkillExport.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/WorkspaceIndexArchive.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/WorkspaceIndexProject.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/WorkspaceSeedCopy.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/WorkspaceSeedSnapshot.kt
  - path: kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/WorkspaceSeeding.kt
  - path: kotlin/distribution/contract/src/main/kotlin/io/github/amichne/kast/distribution/contract/GradleLibraryStamps.kt
  - path: kotlin/distribution/contract/src/main/kotlin/io/github/amichne/kast/distribution/contract/NativeControlInvocation.kt
  - path: kotlin/distribution/contract/src/main/kotlin/io/github/amichne/kast/distribution/contract/configuration/WorkspaceDependencySharing.kt
x-slopsentral-claims: |
  claim management-entry "The JVM management entry handles a leading `--internal-install` before calling `parseManagementCommand`."
    in kotlin/apps/management/AGENTS.md#scope
    pins symbol kotlin/apps/management/src/main/kotlin/io/github/amichne/kast/distribution/cli/KastManagementMain.kt::main
---

# JVM management CLI

## Scope

Use this module for JVM command parsing and lifecycle admission. Keep private installation calls distinct from public syntax.

The JVM management entry handles a leading `--internal-install` before calling `parseManagementCommand`.

Start with [Control dispatch](../../../control-go/internal/frontend/AGENTS.md) to determine whether a request reaches this module.
For JVM calls, trace `KastControlMain` into `KastManagementMain.kt`, then follow the selected `ManagementCommand`.
The parser forwards public query namespaces to the [semantic CLI](../control/AGENTS.md). Keep the argument vector intact.
Use the [Go installation rule](../../../control-go/internal/frontend/AGENTS.md?x-slopsentral-claim=install-routing#scope) when tracing `install skill` or a build selector.
Keep process exit, signal delivery and semantic settlement separate.
A Host that ends without a stop leaves its IDE lock and no retirement receipt. `settleWorkspaceHost` then admits the lock as stale only if the IDE socket that `.port` names refuses a connection, both endpoint leases are free, and Host progress names the absent PID of the lock. An absent PID alone is not proof.

Keep receipt facts separate from passive runtime state.
Keep status passive. Do not start a Host, prepare workspaces or contact release servers.
Preserve foreign files. The Go Control owns replacement and removal; use the existing shutdown owner for retirement.

For public removal, start in [Go reset](../../../control-go/internal/reset/). The following constraints apply to the Kotlin cleanup implementation.

Explicit `uninstall --force` bypasses old payload and receipt ownership admission.
It still needs a canonical deletion scope, an exterior reset fence, and a stable lock.
Record durable retention intent before atomic detachment.
Prove retirement of root-scoped jobs and process incarnations before erasure.
Force retirement admits native worker modes through `NativeControlEntry`.
Use `admitNativeControlProcessInvocation` for observed process arguments.
Exclude management and installer modes.
Reject unavailable process arguments before retirement or erasure.

Remove only the exact selected installation's exterior login entries.
Never signal shared IDEA or Gradle processes.
Keep deletion scope distinct from ownership. Never erase filesystem roots, HOME, or its ancestors.

Force removal carries prerequisites in privately constructed fenced, quiescent, and erased states.
A single-use lease rejects repeated destructive effects. Keep `reinstall` retired; exact repair belongs to the Go `upgrade --repair`.
The Go activation runs `--internal-install managed-retire` from the outgoing installation. Keep that entry until a Go retirement replaces it.
A rejected retirement writes one `ManagedRetirementRejection` on stdout. It names the Host or coordinator and the code its service child reported.
Report kept storage when retirement or cleanup rejects. OS refusal is a finite failure.
The exterior lock stays stable across directory deletion and later reset tries.

Kast writes no agent harness configuration. The Go Control owns `kast agent`, which runs an agent's own commands on the plugin in `share/kast/agent-tools`.
`kast install skill [--output <directory>]` exports the canonical skill. This is the JVM parser’s skill export path.
Identical content returns without writes. Changed, extra, or linked entries reject without overwriting bytes.

Public reset removes the fixed historical paths in `PublicResetScope` and known launcher backups after process retirement.
Keep unrelated extensions and stable locks. Reject ancestor aliases before destructive effects.

The managed root contains one ordinary `installation` directory. Its stable `bin`, `share`, `config`, and `state` paths survive replacement. Ordinary installation locks and the management receipt remain in the managed root; the destructive reset fence and stable lock live beside it. Do not introduce version directories, selection links, or native legacy-layout fallback; the installer owns admitted migration and transaction recovery.

## Managed product and workspace admission

`kast versions [--json]` lists complete stable and preview products.
`kast upgrade` obeys the recorded update policy.
Explicit selectors use `--channel stable|preview`, `--version`, or `--commit`. These selectors are mutually exclusive.
Exact versions and commits create pins. An unqualified upgrade of a pin rejects with `PINNED_BUILD`.
`BuildSelection.kt` owns version admission. `BuildCatalog.kt` admits the catalog and the installed build record.
`ManagementBuilds.kt` lists the builds that `kast versions` prints. The Go Control selects and installs a build.

`ManagedWorkspaceQuery` owns installed-only admission for the CLI. Semantic requests never contact release servers.
The first explicit semantic request trusts one exact `CanonicalRoot`. Discovery and hooks do not create trust or workspace state.
Keep the immutable vendor base separate from exact product components. Keep HOME and the IDE profile private to each workspace.
New workspaces default to `SHARED` and use the Kast-owned shared Gradle home. The `PRIVATE` policy selects a private Gradle home.
With either policy, saved settings can select an external Gradle home through `GRADLE_USER_HOME`. Existing workspaces keep their recorded policy and Gradle home.
`admitWorkspaceCreationSettings` owns both comparisons. An omitted setting means the recorded value, and any other value is a `WorkspaceConfigurationConflict.CreationSetting` before a Host starts. It compares Gradle homes as physical directories.
Builds run with the user's permissions and can use inherited credentials.
`stop` retires the selected workspace generation temporarily. Later explicit requests may prepare it again.
`stop` tries every admitted Host and reports one outcome per workspace. It does not retire the coordinator, because that needs the installation shutdown fence.
`index export` stops one workspace Host under its request lease and writes its settled index storage as one ZIP.
`index import` installs such a file as the seed snapshot only when the IDE distribution, workspace store and Gradle home match.
It names every mismatch and never creates a workspace or grants trust.
Export records the SHA-256 of each Gradle home archive whose file still matches its VFS record.
Import gives a staged record the recipient's modification time only for a file with the same length and digest. It never changes Gradle home files.
The hidden `--content-times` of `index export` gives each record beneath a named Gradle home directory the time that the SHA-256 of its file gives. Only `baseline produce` uses it, because `archive.Pack` writes the same times. Equal files then have equal layers, and a library of equal size with other bytes still looks changed to the IDE.
An absent table, Gradle home or storage tool keeps the producer's times, so IntelliJ indexes those archives again.
`WorkspaceBaseline.kt` owns the manifest of a baseline and the one table that decides which components fit. It decides an index with `decideIndexImport`, as import does.
`--internal-baseline` answers the Go Control only. Its `import keep` keeps an existing snapshot, and its `import replace` takes the shared slot of the Gradle home that the request names. `discard` names one too, because a checkout with another Gradle home can end a change. Both stop at the size that the manifest declares.
`BaselineVacancy.kt` decides whose processes prevent a replacement. Before a replacement, stop only an idle Host or Gradle daemon of the same checkout, and name every other one. To end an interrupted one, stop an idle Gradle daemon of each project also, because it must not hold files between two states.
Before an import takes the shared slot, move a snapshot that a workspace of the store saved there to a slot of its own.
Create no workspace while a restore journal exists. Compare the restore receipt again under `container.lock` when a staged workspace is published.
Keep local captures under the stopped Host and snapshot locks. Capture only settled index storage.
The snapshot is the one seed store for later workspaces. A vanished shared workspace offers its settled index to the snapshot once, then is reclaimed. Only an unproven Host stop or a busy lock keeps it for a later request.
A capture reads the donor's Gradle model only when its decision or record needs the library set.
Preserve an imported project model until its own workspace imports other Gradle cache JARs.
Check Gradle cache availability when selecting a prepared project's files for a new workspace. Missing dependencies leave the portable index usable. The Host decides whether the model is current.
Where cloning is unsupported, a recipient copies the requested storage. A local capture copies an index only within its disk budget.
It copies into an empty or incomplete slot, or after the donor's model changes its Gradle cache JARs.
A replacement also reclaims the workspace of its own checkout, because only a new workspace takes an index. Its receipt records the cause, so a later command can complete it.
Vanished-root reclamation requires an absent root, the exact retired Host generation, no query lease, and settled `.kast` evidence.
`reclaimRetiredGenerations` runs after each runtime change and keeps one index storage for each workspace. A retired generation stays only while its IDE lock or change evidence is unsettled, and without its index.
Interrupted deletion retains its exterior `.removing-ID.json` receipt. Unknown ownership or process state blocks reclamation.

Keep installed bytes, loaded Host identity, update policy, and unresolved replacement state separate in status.
`PassiveApplicationHost.kt` reads the existing application advertisement and admits its exact process incarnation.
It starts no Java process and sends no lifecycle request.
A loaded Host does not establish workspace readiness or compatibility through version equality.
`PassiveSemanticCoordinator.kt` reads the readiness record and asks its exact generation for status. It starts no coordinator.
`COORDINATOR_NOT_RUNNING` needs an exited recorded process, or neither a record nor a socket. Report every other gap as unknown.
`NOT_OBSERVED_BY_COORDINATOR` describes evidence that the coordinator does not collect. It does not describe a compiler epoch or workspace readiness.

Source checks do not establish native acceptance, stable publication, or public bootstrap activation.
Read the [release guide](../../../guidance/release.md) for the release gates.

Run focused `:distribution:cli:test` selectors first, then affected contract, architecture, JSON, and knowledge guards. Native compilation and acceptance are separate evidence boundaries.

## Control payload

The Control archive holds the Go executable at `share/kast/libexec/kast-management`, the JVM libraries under `lib`, and `share/kast/frontend.json`.
`-PkastControlPlatform` selects the target. The executable cross-compiles, so any host assembles any target.

## Navigation

- [KastManagementMain.kt](src/main/kotlin/io/github/amichne/kast/distribution/cli/KastManagementMain.kt)
- [ManagementCommand.kt](src/main/kotlin/io/github/amichne/kast/distribution/cli/ManagementCommand.kt)
- [ManagementStatus.kt](src/main/kotlin/io/github/amichne/kast/distribution/cli/ManagementStatus.kt)
- [ForceInstallationReset.kt](src/main/kotlin/io/github/amichne/kast/distribution/cli/ForceInstallationReset.kt)
