# Can an agent migrate OkHttp and keep its customers working?

**Closed.** See the [source pilot and decision](agent-okhttp-result.md).
The estimates below preceded the pilot.

The [release study](agent-long-task-plan.md) needs one task long enough for
setup to be a small part of the exchange. Our third proposal is the
[OkHttp 4.0.0 upgrade](https://github.com/square/okhttp/blob/911c5bf5b27e8378f209861a16a9da4cc54cfff7/docs/upgrading_to_okhttp_4.md).
The migration itself was the release's purpose. The measurements below describe
the task and the checks we ran while building it. See [the audit](agent-long-task-audit.md)
for decisions on assigning agents.

## What must ship together?

Port [the 3.14.2 library](https://github.com/square/okhttp/tree/b8b6ee831c65208940c741f8e091ff02425566d5/okhttp/src/main)
to Kotlin. Existing Java binaries must continue to work. Java code must still
compile, and Kotlin clients must be able to use properties, factories, extensions
and migration aids. Preserve request, cache, connection and protocol behavior.
Add a regression test. Deliver one JVM library, leaving other modules, Android
deployment and publication outside the task.

The checkout starts with 103 Java sources and no upstream history. A generated
version adapter, two checked EOFException changes and the Okio upgrade from
1.17.2 to 2.2.2 are supplied. The documented final accessors on OkHttpClient
and Kotlin nullability changes apply. Internal implementations can change.
The tool accepts mixed code during development. The submitted implementation
must be Kotlin and must stand on its own without an old library or a shortcut
through a bundled implementation.

The model for navigation uses Gradle 9.6.1 with the Kotlin 2.4.0 plugin.
Both groups get the same separate offline build with Kotlin 2.0.21 in
language and API mode 1.9, JDK 21, Java 8 API restrictions and JVM 8 bytecode.
Both can search, edit, script a conversion, compile and run tests repeatedly.
All commands go through the same recording interface. Only the Kast group
gets read-only queries and this request.

> Please use Kast for relevant navigation. Its read-only commands include find,
> uses, query, callers, callees, implementations, walk, impact and check.
> Search and editing in sh remain available.

In a rehearsal, setup including that extra line took 1,097 visible tokens
against 1,053 for source alone. The 44-token difference includes the command
listing. Measure each actual assignment independently. The full totals retain
all setup, help and failed queries. We cannot see provider-injected tools,
replayed context or billing.

## Why it might reach 200,000 tokens

| Production inventory | Raw | Filtered and deduplicated | Also strip indentation |
| --- | ---: | ---: | ---: |
| Java starter, 103 files | 225,918 | 108,463 | 97,712 |
| Adjusted Kotlin reference, 99 files | 215,531 | 104,703 | 94,456 |

Exclude comment-leading lines, imports, package declarations, blank lines,
standalone delimiters, the version, Android platform adapter, cipher constants,
Huffman implementation and the HPACK fixed table. Remove repeated normalized
four-line blocks within each inventory. The two inventories are available
work. An automated conversion may expose only a small fraction of the output.
The reference is never in a runner's checkout.

Earlier estimates assumed tens of thousands of tokens of diagnostics.
We instead measured specific existing materials. In the table below, each
fraction estimates how much of a material might appear once in a useful
exchange. No diagnostic output, fixes, retries, setup or handoff are included.

| Material | Distinct tokens | Selective | Extensive | Close port |
| --- | ---: | ---: | ---: | ---: |
| Read existing Java | 108,463 | 60% | 80% | 90% |
| Write Kotlin | 104,703 | 80% | 90% | 100% |
| Read distinct constraint and failure explanations in Java comments | 12,456 | 25% | 50% | 65% |
| Inspect signatures with compatibility concerns | 3,769 | 40% | 75% | 85% |
| Inspect Kotlin usages and diagnostics examples | 8,511 | 55% | 85% | 100% |
| Inspect the public HTTP tests and peer | 1,536 | 25% | 75% | 90% |
| Inspect seven Java test suites | 14,777 | 10% | 25% | 50% |
| **Estimated exchange** | | **160,005** | **202,138** | **230,901** |
| **Also strip indentation** | | **144,704** | **183,112** | **209,255** |

The seven suites cover Protocol, ResponseBody, Cookie, Request, Headers,
MediaType and MultipartBody. A heavily scripted port could use even less.
At respective shares of 25%, 35%, 5%, 10%, 25%, 10% and 5%, the estimate
falls to 67,783 tokens or 61,211 without indentation. None of these scenarios
is a lower bound or a forecast.

### What the maintainers revised

The branches diverged at [0f87d95c](https://github.com/square/okhttp/commit/0f87d95c7de96ae028fb403f57ade0c7f8fca33f).
Three Java files also changed on the maintenance branch before 3.14.2.
We followed first parents to the 4.0.0 release. Of 178 commits touching core
source, 97 introduced distinct intermediate lines absent from both releases.
Of the 95 Kotlin files retained for this check, 87 changed more than once.
The [revision counts](agent-navigation/okhttp-revisions.tsv) total 1,679
transient lines and 20,720 tokens. Two counters agreed.

This check excludes the entire HPACK file, the platform and table files
listed above, short lines, annotations, blank lines, imports, comment-leading
lines and whitespace differences. Each normalized line counts only once,
at first appearance. Some refactorings and renames remain. The
[RealConnection port](https://github.com/square/okhttp/commit/489ff2acf353732d4917ed85f3825f961003a713)
introduced 51 such lines across four touched files. The
[RealWebSocket port](https://github.com/square/okhttp/commit/0fbd3e3da283fbce80d8997a1b5bcda4e19216b7)
introduced 17 across five. The counts exclude changes that survived into
the release, such as [restoring status code zero](https://github.com/square/okhttp/commit/2e76e042).
These are changes across a development branch. They add zero tokens to the
scenarios and to every model score.

## How can we tell if the port works?

Reconstruct the exact submitted patch in a fresh checkout with no compiler
state from development. Compile production first. Separate the participant's
own tests from all supplied checks. Record unreached groups explicitly.

| Check | Evidence required |
| --- | --- |
| JVM contract | 734 public and protected entries from the 3.14.2 jar, including checked exceptions, with the published changes such as the 26 final accessors |
| Existing Java customers | Unchanged binaries compiled against 3.14.2 run against the submission. Recompile the same external sources separately. |
| Historical suite | 521 active tests in external packages and exactly three known ignored cases |
| Additional Java cases | Four public and seven hidden, including real loopback HTTP/1.1, HTTP/2, TLS, WebSocket, connection reuse, cancellation and cache behavior |
| Kotlin customers | Three public and three hidden runtime cases compiled as separate customers |
| Kotlin migration | 50 compile-only examples and four diagnostic groups, covering errors, suppressed legacy calls, warnings and unsafe input |
| Source review | Complete, maintainable Kotlin, no shortcuts, useful migration advice and a meaningful passing regression |

The selected historical customers omit tests bound to internals and unrelated
integration fixtures. Eighteen examples are outside the independent Kotlin
consumer set. The suite samples behaviors and avoids requiring a particular
internal organization. It cannot establish full protocol or platform parity.

### How we tested the grader

* All 532 active Java cases passed against the old release. Kotlin examples
  failed against the starter. The published new jar and the adjusted source
  reference both passed all 538 active cases with three ignored.
* The modern compiler made a generated no-argument delete overload final.
  This broke Java subclassing. The reference uses an explicit open overload
  to match the published jar. This is one of six negative controls. Others
  exercise Java checked exceptions, a missing Kotlin factory, incorrect
  values, deprecation support and cache selection. The cache error passed
  every public check and failed a hidden assertion.
* A reference variant changed the body, name, file and callers of an internal
  method policy. Its submitted patch passed all 19 stages including a new
  regression. It shares most code with the reference.
* A scripted partial port of Protocol initially failed to compile without
  `@JvmStatic`. Fixing it made all 532 Java cases and a regression pass.
  The grader still rejected it. It left 102 Java files and neither group of
  Kotlin customers compiled. The six runtime cases were unreached.
* A forced interruption preserved the outstanding request. The interface
  refused to continue the interrupted session. A reviewer can reconcile
  action order, exact displayed text after clipping, elapsed time, exclusions
  and the submitted patch independently.

The common [qualification and pairing rules](agent-long-task-plan.md#decide-before-launching-any-agents)
apply. Also require a complete port, passing consumer builds and a passing
new regression. An old test failure alone cannot establish room for improvement
on this upgrade. The independent reviewer must confirm a meaningful pass and
a separate failure on new behaviors, including the reason for each.
An eligible pilot never supplies a comparison control.
