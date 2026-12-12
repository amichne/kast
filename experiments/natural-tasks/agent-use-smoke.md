# How agents used Kast on a Kotlin signature change

On 2026-12-12 a coding agent used Kast to change a repository method in
[Reposilite at `731001f2`](https://github.com/dzikoysk/reposilite/tree/731001f29eabf37e29259c409f8806b40748a0db).
The agent changed four lines. A second version omitted one of those lines.
Both compiled. Only the four-line patch preserved the application’s storage behavior.

This was a development exercise with fresh Codex agents, Kast 0.0.5410
([`a6a2ba44`](https://github.com/amichne/kast/commit/a6a2ba448214b47a595528e085245a231752fdae))
and successive edits to the [skill](../../agent-tools/skills/kast/SKILL.md).
Keep these observations out of the [Pi evaluation](README.md).

## Reproduce the review

Use a disposable checkout at the revision above, with JDK 21 and the project’s Gradle wrapper.
The edit request was to put `configuration` before `name` on `ConfigurationRepository.saveConfiguration`
and preserve the public facade API. Both parameters are strings.

1. Change the parameter order on [the interface][interface] and its [in-memory][memory] and [SQL][sql]
   overrides. Leave the rest of the tree alone. Keep the diff against the original HEAD.
2. Run the commands below. Look at the call bound to the interface even though neither override has a direct use.
3. Change only the delegation at [ConfigurationFacade.kt line 27][facade] to
   `configurationRepository.saveConfiguration(configuration, name)`. Run the same commands again.

```sh
dir=reposilite-backend/src/main/kotlin/com/reposilite/configuration
kast recipe dispatch-sites --name saveConfiguration --file "$dir/ConfigurationRepository.kt" --line 23
kast recipe affected --base HEAD
```

| Diff | Untouched use reported by `affected` | Review decision | Independent Kotlin check |
| --- | --- | --- | --- |
| Three declarations | `ConfigurationFacade.kt:27` | The facade writes the key as content and the content as key. Change its delegation. | Compiles, then fails the facade update assertion. |
| Same declarations plus delegation | `RemoteSharedConfigurationProvider.kt:34` | Keep the [provider][provider] call. It still supplies the name first to the facade. | Insert, update, named arguments and provider round trips pass against in-memory storage and H2. |

`dispatch-sites` found the interface, both overrides and one call.
The agent traced the arguments in source to decide which way they flow.
The grader compiled seven upstream Kotlin files with Kotlin 1.9.23, Exposed 0.49.0 and H2 2.2.224.
The original code also compiled and failed the new positional repository contract.
Three Journalist artifacts were unresolved in the import. An offline full build also lacked annotation processors.
The checks cover the selected paths and the imported source model.

## Agent runs, newest first

The command counts below come from the per-run CLI records. Each row groups related runs.
A command includes help and status reads. The separate verification calls are excluded.

| Run names | Kast calls | What the agent established |
| --- | ---: | --- |
| `review_guided`, `review_b` | 11 + 8 | Identified the missed delegation on the broken diff and reported no regression on the working diff, respectively. Seven of the first review’s calls checked startup status. |
| `configuration` | 5 | Selected the interface with `dispatch-sites`, preserved the facade API and edited the four required lines. |
| `recheck`, `rename` | 9 + 9 | Both selected the stream overload of [writeFileChecksums][stream] and its uses at lines 52 and [90][deploy]. Both left the byte-array overload and [metadata call][metadata] alone. One caller stayed unproven. |
| `delivery` | 11 | A bound rule named `finish()`, which clears the handlers. Correcting its parameter list to `["kotlin.Int"]` identified the method that executes one. Both rules bound successfully. |
| `details`, `context` | 10 + 15 | Recovered two uses of private [findDetails][details] and one of [isAuthorized][context]. Reviewed Expressible 1.3.6 bytecode before declaring the two in-place callback rules. |
| `migration` | 11 | Three direct calls left out a `::label` reference. The full reference list identified `queue.batch`. The agent adapted the reference, followed an import alias and kept a named call. All 11 behavior checks passed. Omitting the adapter compiled and failed the batch assertion. |
| `refresh`, `queue` | 6 + 13 | Declined a single-invoker rule when both update and retry ran the callback. On the queue, distinguished zero-argument `drain()` from the counting overload. |

The 11 tool-using agents made 108 calls. There were 89 exits of 0, 16 of 10 and three of 2.
Exit 10 included rejected and qualified answers. Each of five callback investigations recovered
the retained callers and the source uses separately. Four agents wrote or corrected a rule.
The applied rule ID and SHA-256 matched the bound pack and the resulting connection in each case.
These attributions depend on the declared effects. The delivery example shows why binding alone cannot establish behavior.

Kast was optional for the configuration edit and the first two independent reviews.
The editor and the reviewer of the working patch used it. The reviewer of the broken patch
found the same defect with source tools alone. A fresh reviewer then used Kast on that patch.
Two further source-only agents agreed on the stream rename and passed the same 11 migration checks.
All other Kast runs explicitly requested the tool. These were selected tasks with shared caches
and some warm workspaces. They establish no adoption rate, speedup, token savings or superiority over source search.

## What changed in the skill

- [Selection and signatures](../../agent-tools/skills/kast/recipes.md#select-exactly) cover overloads,
  raw query `--in` versus recipe `--file`, and the incompatibility of `--library` with `--kind`.
- [Signature changes](../../agent-tools/skills/kast/recipes.md#follow-declaration-relations) now include
  callable references, dispatch through interfaces and tests with unequal values.
- [Caller recovery](../../agent-tools/skills/kast/public-cli.md#recover-callers-after-callback-rejection)
  uses the issued requests and standard input. The first rename attempt passed a process-substitution path
  and got exit 2. The repeat used standard input directly. Both took nine CLI calls.
- The [rule guide](../../agent-tools/skills/kast/public-cli.md#define-a-rule-when-asked) checks the resolved
  dependency implementation. Here `Result.peek` and `Result.flatMap` invoke once on success and skip on error.
  The callers depend on `AT_MOST_ONCE` rules. The lexical `findFile` caller was already proven without a pack.

[interface]: https://github.com/dzikoysk/reposilite/blob/731001f29eabf37e29259c409f8806b40748a0db/reposilite-backend/src/main/kotlin/com/reposilite/configuration/ConfigurationRepository.kt#L23
[memory]: https://github.com/dzikoysk/reposilite/blob/731001f29eabf37e29259c409f8806b40748a0db/reposilite-backend/src/main/kotlin/com/reposilite/configuration/infrastructure/InMemoryConfigurationRepository.kt#L26
[sql]: https://github.com/dzikoysk/reposilite/blob/731001f29eabf37e29259c409f8806b40748a0db/reposilite-backend/src/main/kotlin/com/reposilite/configuration/infrastructure/SqlConfigurationRepository.kt#L48
[facade]: https://github.com/dzikoysk/reposilite/blob/731001f29eabf37e29259c409f8806b40748a0db/reposilite-backend/src/main/kotlin/com/reposilite/configuration/ConfigurationFacade.kt#L26-L27
[provider]: https://github.com/dzikoysk/reposilite/blob/731001f29eabf37e29259c409f8806b40748a0db/reposilite-backend/src/main/kotlin/com/reposilite/configuration/shared/infrastructure/RemoteSharedConfigurationProvider.kt#L34-L41
[stream]: https://github.com/dzikoysk/reposilite/blob/731001f29eabf37e29259c409f8806b40748a0db/reposilite-backend/src/main/kotlin/com/reposilite/maven/Repository.kt#L51-L54
[deploy]: https://github.com/dzikoysk/reposilite/blob/731001f29eabf37e29259c409f8806b40748a0db/reposilite-backend/src/main/kotlin/com/reposilite/maven/RepositoryService.kt#L88-L90
[metadata]: https://github.com/dzikoysk/reposilite/blob/731001f29eabf37e29259c409f8806b40748a0db/reposilite-backend/src/main/kotlin/com/reposilite/maven/MetadataService.kt#L68-L71
[details]: https://github.com/dzikoysk/reposilite/blob/731001f29eabf37e29259c409f8806b40748a0db/reposilite-backend/src/main/kotlin/com/reposilite/maven/RepositoryService.kt#L112-L165
[context]: https://github.com/dzikoysk/reposilite/blob/731001f29eabf37e29259c409f8806b40748a0db/reposilite-backend/src/main/kotlin/com/reposilite/shared/ContextDsl.kt#L66-L118
