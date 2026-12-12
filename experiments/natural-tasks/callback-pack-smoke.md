# Callback effect packs on Reposilite

On 2026-12-11 I followed the bundled Kast skill from discovery through caller recovery on Linux x86-64.
This is a manual CLI smoke test. It measures neither agent adoption nor repair success or token savings.
Keep it out of the [paired evaluation](README.md).

**Main finding.** The same scoped reference query reported complete with zero items, then complete with one item
after the dependency setup changed. For agent decisions, check the imported model when source and results disagree.
A second risk is specific to packs. The verdict recipe can drop the only evidence of a declared invoker.

## Issue triage against the open PR

Reviewed [PR #1635](https://github.com/amichne/kast/pull/1635) against `5f01d4038` on 2026-12-11.
The review started at `1e7653b41`. The update to [`fd127b469`](https://github.com/amichne/kast/commit/fd127b469208963d92b3404fb8fde6f6d6432bcd)
only changed the reviewed test inventory. The installed results below remain evidence about `0.0.5339`.
The comparisons use PR source, tests and a separate recipe replay.

| Tracking | Remaining work |
| --- | --- |
| [#1636](https://github.com/amichne/kast/issues/1636) · bug | Qualify empty references and callers when a missing dependency prevents receiver resolution. A two-root reproduction below removes callbacks entirely. |
| [#1637](https://github.com/amichne/kast/issues/1637) · bug | Preserve model and attribution in the compact verdict recipe. #1635 supplies named rows and attribution to the canonical query. The recipe still discards the proof. |
| [#1638](https://github.com/amichne/kast/issues/1638) · bug | Explain restored coordinator state and offer safe recovery. Preserve socket ownership checks. |
| [#1639](https://github.com/amichne/kast/issues/1639) · enhancement | Surface the JVM selection cause during Gradle import. [#1598](https://github.com/amichne/kast/pull/1598) handles invalid Kast settings before preparation. |
| [#1640](https://github.com/amichne/kast/issues/1640) · enhancement | Distinguish a rule-count violation from syntax errors during decoding. Selection policy and rule verdicts are separate. |

### Findings without a new ticket

- **Caller rows and rule checks.** #1635 introduces typed attribution on proven edges and distinguishes applicable,
  compiler-proven, contradicted and unproven rules. Continue to review the declared behavior against source.
  Matching a member such as `clear` does not establish that it invokes the stored callback.
- **Malformed files.** The PR's [selection test](https://github.com/amichne/kast/blob/fd127b469208963d92b3404fb8fde6f6d6432bcd/protocol/contract/src/test/kotlin/io/github/amichne/kast/protocol/contract/CallbackEffectPackSelectionTest.kt)
  deliberately rejects a file consisting of `{` even under named selection. Its identity is unknown.
  A duplicate rule or pack ID confined to a known, unselected pack can be skipped. Keep these cases separate.
- **Recovery.** [#1438](https://github.com/amichne/kast/issues/1438) already tracks guidance and omission samples
  on a retained rejection. [#1618](https://github.com/amichne/kast/issues/1618) covers the related impact recipe.
  The Java SAM probe below is outside the documented Kotlin binding surface. Its rejection alone does not
  establish a defect in that contract.

### Additional checks

With identical Kotlin sources and Gradle configuration, I ran the [#1636 fixture](https://github.com/amichne/kast/issues/1636)
in two fresh roots. With `holder.jar` missing, both references and callers reported exhaustive zero, and
`find` marked the use text-only. With the jar present, both queries reported one item and `find` resolved it.
Diagnostics for the use file changed from four errors to zero. Neither root used packs or lambdas.

I replayed one captured symbol page with each of the six [attribution fixtures](https://github.com/amichne/kast/tree/fd127b469208963d92b3404fb8fde6f6d6432bcd/protocol/wire/src/test/resources/caller-attribution)
in turn at `.document.items[0].connections[0].attribution`. A scripted query adapter applied the PR recipe's
own filter with jq. All six JSON outputs were byte-identical, as were all six text outputs.
This isolates the projection. It does not establish which rows a PR Host would emit for that page.

In a detached worktree at `fd127b469`, all 31 selected PR tests passed.

```sh
./gradlew :protocol:contract:test --tests '*CallbackEffectPackSelectionTest' --tests '*CallbackEffectPackIngressTest' \
  :protocol:wire:test --tests '*RelationCallerAttributionWireTest' \
  :relation:contract:test --tests '*CallbackCallerRowTest'
```

Two additional local checks against `CallbackEffectPackIngress.inventory` reproduced [#1640](https://github.com/amichne/kast/issues/1640)
on that head. The ordinary bounded test fixture prevented construction of 1,001 rules with `TOO_LARGE`.
Encoding an external pack with an ordinary list of typed rules let the parser see both sizes.
It admitted 1,000 rules and returned `MalformedDocument` for 1,001. The local checks were temporary.
The PR was neither installed nor modified on GitHub.

## Reproduction

- Installed developer build `0.0.5339`, commit `18cfe0045f8e84899007a1d407219bcfc50972f6`.
  The installed recipes and public CLI guide matched that source byte for byte. Skill edits were made on
  `5f01d4038f2377f144c3901e6c7dbad6a52f666d` and exercised against the installed CLI.
- Use the [published Kotlin SWE-Bench base](https://github.com/Kotlin/kotlin-swe-bench/blob/a13371d9f5ac9cddde88f5372579a9703bdabc20/tasks/benchmark_2.0/dzikoysk_reposilite-2114/task.toml)
  recorded in [candidates.json](candidates.json). The integrated fix parent differs. This checkout has 262 tracked Kotlin files.
- Start from a full disposable clone whose build you trust. Use a Gradle home configured with a full JDK 21
  for Gradle 8.6. The first semantic request trusts that root.

```sh
git clone https://github.com/dzikoysk/reposilite.git
cd reposilite
git checkout --detach 731001f29eabf37e29259c409f8806b40748a0db
kast find MavenFacade --fields ref --json
kast find writeFileChecksums --fields ref,lines --json
kast query --name writeFileChecksums --relation references --output occurrences --json
kast query --name writeFileChecksums --relation callers --json
```

## Reposilite checks

Read [Repository.kt lines 51–64](https://github.com/dzikoysk/reposilite/blob/731001f29eabf37e29259c409f8806b40748a0db/reposilite-backend/src/main/kotlin/com/reposilite/maven/Repository.kt#L51-L64)
first. The byte-array overload delegates to the stream overload. Two other call expressions appear inside
`flatMap` in `MetadataService.kt:71` and `RepositoryService.kt:90`. Count the three expressions separately
from the two declarations. A source use alone does not prove who invokes the lambda.

### First import with the project repositories

`MavenFacade` returned one declaration at lines 41–106 and 17 use sites, with zero text-only matches.
The Host recorded 67,249 scanned files and 66,156 scheduled for indexing, including dependencies.
Gradle reported success. A request for the Expressible POM via the project's Maven mirror returned HTTP 403.
`kast diagnostic check --path reposilite-backend/src/main/kotlin/com/reposilite/maven/Repository.kt --max-diagnostics 20 --json`
returned 20 errors including unresolved `Result`, `DigestUtils`, `flatMap` and `inputStream`.
Treat the following as observations on that imported model.

| Probe | Observed result |
| --- | --- |
| `find writeFileChecksums --fields ref,lines --json` | Exit 0 in 4.46 s, **complete false**. Both overloads had refs and `RELATION_INCOMPLETE`. All three expressions appeared under `text_only`. |
| Name and exact-ref callers, name-based reference occurrences | Exit 10. The combined callers request reported `INCOMPLETE_EXECUTION` and `RELATION_INCOMPLETE`. No absence proof. |
| Callers of `getAccessTokens` and `asVersion` | Both rejected with `INCOMPLETE_EXECUTION`. |
| `isAlive` scoped to `web/HttpServer.kt` | Both references and callers completed with zero items. Inspect `status/application/StatusPlugin.kt:63` before claiming no source uses. The nested expression `webServer.get().isAlive()` requires receiver resolution. |
| Two candidate rules, `kast packs check --json` | Exit 10, qualified. The Kotlin rule bound, the Java candidate returned `RULE_UNRESOLVED`. |
| Callers of `updateMessage` with `--packs=reposilite` | Exit 0, no named callers, declared-effects model and no applied rules. The rule concerns the transform argument, so asking about calls to the registration function does not exercise it. |

To repeat the binding comparison, use the skill's format with two files, one rule per pack,
and `kast-probe/*.json` in a temporary root manifest. Both rules use parameter 0 and pack version 1.

| Pack and rule | Owner, function and single parameter | Effect and source |
| --- | --- | --- |
| `reposilite`, `error.updateMessage` | `com.reposilite.shared.ErrorResponse.updateMessage(kotlin.Function1)` | `IN_PLACE`, `EXACTLY_ONCE`. The body calls `transform(message)` directly in `shared/ErrorResponse.kt`. |
| `expressible`, `result.flatMap` | `panda.std.Result.flatMap(java.util.function.Function)` | Exploratory Java SAM case, `IN_PLACE`, `AT_MOST_ONCE`. [Expressible 1.3.6 sources](https://repo.maven.apache.org/maven2/org/panda-lang/expressible/1.3.6/expressible-1.3.6-sources.jar) call `function.apply(get())` only on success. The public contract describes Kotlin functions. |

### Repeat with Maven Central available

I stopped only the disposable workspace Host, added `allprojects { repositories { mavenCentral() } }` to
`init.d/central.gradle` in the dedicated Gradle home, and repeated the reads with that same `GRADLE_USER_HOME`.
The upstream tracked files stayed unchanged. I removed the probe manifest and pack files after each pass.
The first lookup including the second import took 204.7 s. These are single observations with concurrent checks,
different caches and different dependency inputs. Do not infer a speed difference.

| Probe | Result with Maven Central |
| --- | --- |
| `Repository.kt` diagnostics, library lookup | Zero diagnostics for this file. `kast query --library panda.std --name Result` went from zero to one item. This does not establish a clean build. |
| `writeFileChecksums` | Find completed. The byte-array overload had the metadata use. The stream overload had the delegation and repository service uses. The reference query returned exactly those three sites. |
| Exact callers of each overload | Both exited 10 with `INCOMPLETE_EXECUTION`. The stream preview kept the delegation. Retained omissions identified the two service sites as unsupported. |
| Pack comparison | The Kotlin rule still bound. The Expressible rule still returned `RULE_UNRESOLVED` even though the library was visible. Selecting it rejected the checksum query. Calling `updateMessage` with or without the Kotlin pack gave `INCOMPLETE_EXECUTION`. Binding alone cannot close an unrelated gap. |
| `HttpServer.isAlive` | References now returned one occurrence in `StatusPlugin.kt:63`. Callers rejected with `CALLBACK_GRAPH_UNPROVEN` and `EXTERNAL_CALLABLE`. Replaying the exact-ref `seedQuery` recovered one use. |
| `getAccessTokens`, `asVersion` callers | Both changed to `CALLBACK_GRAPH_UNPROVEN`. The former retained four proven callers and reported nested callback execution. The latter reported an unproven dependency contract. |

Repeat the zero-to-one comparison in each environment with the same declaration scope.

```sh
file=reposilite-backend/src/main/kotlin/com/reposilite/web/HttpServer.kt
kast query --name isAlive --in "$file" --relation references --output occurrences --json
kast query --name isAlive --in "$file" --relation callers --json
```

The priority for the Host is to explain dependency gaps before a complete empty answer is used as an absence proof.
Add a regression case with a missing receiver dependency, restore it, then check both the relation and its qualifications.
The two imports isolate the effect of environment changes from source edits. They do not identify the internal cause.

For `INCOMPLETE_EXECUTION`, inspect `.document.rejection.detail.evidence.nextQuery.request`. Passing the inner
`READ_RESULT` object to `kast query --request` returned exit 2. Using its result and cursor with
`kast result read --ref "$result" --cursor "$cursor" --json` returned the qualified page, exit 10.
Inspect `.document.omissions` while the result is available. Preserve the prepared environment across commands.
Dropping `GRADLE_USER_HOME` caused `CONFIGURATION_CONFLICT` and restoring it recovered the page.

## Controlled comparison

Use a separate Gradle 9.9.2 project with the Kotlin JVM plugin 2.4.21 and Maven Central.
Copy Reposilite's unchanged `reposilite-backend/src/main/kotlin/com/reposilite/storage/Comparators.kt`
into `src/main/kotlin`. Add this synthetic `Steps.kt` beside it. This isolates a named registration function
from the constructor and library callbacks in the real project.

```kotlin
package demo

import com.reposilite.storage.VersionComparator

class Steps {
    private val pending = mutableListOf<() -> Unit>()
    fun step(block: () -> Unit) { pending.add(block) }
    fun run() { for (block in pending) block() }
    fun clear() { pending.clear() }
}
fun target() = VersionComparator.asVersion("1.0")
fun register(steps: Steps) { steps.step { target() } }
fun direct() { target() }
```

Run `kast find target --fields ref --json`. Copy the unique declaration ref unchanged.
Follow the [bundled procedure](../../agent-tools/skills/kast/public-cli.md#callback-effect-packs).
For multi-file cases change the manifest entry to `kast/packs/*.json`. Restore the original pack between cases.
The two tutorial JSON blocks passed the published schemas and the live check and query.

| Probe | Observed result |
| --- | --- |
| No manifest, `kast packs check --json` | Exit 10, `MANIFEST_MISSING`. |
| Callers of `target`, no flag | Exit 10, `CALLBACK_GRAPH_UNPROVEN`. The preview retained `direct`. Only the exact-ref request supplied `seedQuery`. Replaying it returned uses owned by `register` and `direct`. |
| Named pack and bare `--packs` | Both exited 0. Only `direct` appeared in items. The callback binding identified `demo.Steps.run`. Completion recorded `acme-steps` and `steps.step`. |
| Same query without packs after success | Exit 10 again. No carryover observed. |
| Callers of `register` with the pack | Exit 0, declared-effects model, empty rule list. Selection alone does not establish use. |
| Callers of `asVersion` | Exit 10 with and without the Steps pack. The baseline reported `DEPENDENCY_CONTRACT_EFFECT_UNPROVEN`. The real comparator uses lazy `Sequence.map`. |
| Missing pack ID, absent member, or parameter index 1 | Exit 10 with `UNKNOWN_PACK_ID`, `RULE_UNRESOLVED`, or `RULE_PARAMETER_OUT_OF_RANGE`, respectively. |
| Second pack with a nonexistent member | Check qualified with both bindings. Bare selection failed. Named selection of the good pack succeeded. |
| Second file containing only an opening brace | Even the good named selection failed with `MALFORMED`. All files must load before selection. |
| 1,000 uniquely named rules for absent functions | Check returned all 1,000 binding failures in 218,220 bytes. Adding one rule produced only `MALFORMED`. Both exited 10. Single observations under concurrent build load. |
| Deliberately false claims in the disposable control | Naming `clear` bound and completed with `demo.Steps.clear`. Substituting `IN_PLACE` with `EXACTLY_ONCE` also completed. Source shows only `run` invokes the callback. |

## Where agents lose evidence

1. **The verdict recipe hides the key answer.** With `--packs=acme-steps`, `kast recipe verdict --ref "$ref" --relation callers`
   reported exhaustive coverage, one item, one excluded callback and complete evidence. It omitted both the invoker and
   the model. The full query preserved them. Teach the direct route now. A future recipe should preserve model, rule
   identity and declared invokers separately from named items, including when there are zero named items.
2. **A green check can endorse a wrong attribution if read as proof.** Label binding as signature matching in help
   and check output. Require source review before opting in. A useful next test asks an agent to decline the
   plausible but false `clear` rule and explain why. No model participants ran here.
3. **Diagnoses lose precision.** Distinguish malformed syntax from exceeding 1,000 rules. Offer a compact inventory
   with counts and failed rule IDs. On a name-based rejection, point to exact-ref recovery when `seedQuery` is absent.
4. **Startup friction can preempt discovery.** Both find and check exited 5 with a readiness rejection on this
   restored machine. Status showed no coordinator. A stale readiness PID was absent and the socket refused connections.
   Moving aside the stale record alone changed the failure to ownership rejection. Isolating the stale socket as well
   allowed startup. This is a single environment observation. Test restored installations with a dead peer and stale
   socket before prescribing any automatic cleanup. The shared Gradle home selected JDK 25, incompatible with 8.6.
   A Java 21 runtime without javac also failed. Public output collapsed both into `GRADLE_JVM_UNAVAILABLE`.
   Host logs distinguished `DECLARED_JAVA_UNSUPPORTED` from `DECLARED_HOME_INVALID`. A dedicated Gradle home with
   the wrapper cached and Temurin 21.0.8 available let the import proceed.

## Verification and next run

The changes route agents from the short skill to local authoring instructions. They leave CLI and Host semantics
unchanged. Run these source checks from Kast with the repository toolchain (including Node 24.21.0 for prose).

```sh
./gradlew :cli:test --tests '*PublicSkillCommandDriftTest' --rerun generateKastAgentTools verifyDocumentationGlossary
mise run json
uv run --locked --project packaging pytest -q packaging/tests/test-agent-onboarding.py packaging/tests/test-public-query-generation.py packaging/tests/test-kast-recipe.py
```

Four CLI tests passed including typed decoding of the examples. The packaging run passed 124 tests and 28 subtests.
JSON and glossary checks passed. Both generated plugin trees contained the new route and copies of the authored
recipes and public CLI guide. These checks cover local generation. No agent installation or release was updated.

In a future agent session, give only the source and the question “Who runs target, and what can you prove?”
Check that the agent identifies the direct caller, reports the unresolved callback, and leaves an unconfigured
workspace unchanged. Then request an explicit rule, inspect the resulting diff, and require the answer to
distinguish the declared invoker from compiler evidence. Run a separate case with two possible invokers and
expect the agent to decline a single-invoker rule.
