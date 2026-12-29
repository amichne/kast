# Does the CI task transfer to Java?

## Conditional replication plan, 29 December 2026

Choose the external cases before seeing any [KotlinPoet path results](ci-routes.md).
A second codebase and a second compiler can reveal whether a gain depends on one
set of helpers or a Kotlin-specific pattern. Use the same single shortest proof
per test, cutoff of four calls, five distinct production files, time allowance,
quality measure and external-agent setup. The projects were used for earlier
[overload migration](overloads.md) calibration. No path selections below depend on
agent or Kast output.

### Changes and tests

Generate the call graphs with `java ApiBindings.java --graph` on the original
sources in the [pinned workspaces](overload_workspaces.py). Use JDK 21 and the
resolved test dependency classpath. Include explicit Java method invocations
resolved to declarations in the source tree. Lambdas inherit their enclosing
method. Methods in nested classes have their own calls. Do not follow method
references, constructors, initializers or runtime dispatch. Start from methods
in the test source root annotated with JUnit 4 or Jupiter `@Test`, Jupiter
`@ParameterizedTest`, and public no-argument void `test*` methods on subclasses
of JUnit 3 `TestCase`. A parameterized test gets one row per method.

Apply the [KotlinPoet selector](ci_routes.py) separately to each graph.
This gives ten eligible sets for Gson and 44 for Commons Lang. Select six
and twelve, respectively. Cover the most previously unseen tests at each
step. Break ties by the largest sum of shortest distances and then ascending
case ID. This covers 3,589 of 3,988 distinct reachable tests in a third of
the available sets. Freeze the order below.

| Project | Case IDs in selection order | Required decisions | Distinct tests | Call sites with reuse |
| --- | --- | ---: | ---: | ---: |
| Gson | 01, 05, 10, 07, 08, 02 | 4,893 | 1,234 | 12,769 |
| Commons Lang | 01, 04, 02, 12, 03, 11, 21, 35, 09, 10, 37, 22 | 6,048 | 2,355 | 17,163 |

SHA-256 of each compact graph from `ci_routes.freeze`, including its test inventory

- Gson `0080748f2d6de4da9195deb6a67bcff0eba024215c94af5c9b2641616f39379a`
- Commons Lang `6ed09e304d411f4300e21977b7520c9a9c09234394d75c0366f4e24f149156b4`

### Guard against an expensive repeat of an easy task

Proceed after checking the KotlinPoet tracer. Screen the Java family with source
alone in the same way, sorting within project and taking the smallest SHA-256 of
`routes-java-20261229:` plus ID per consecutive group of three. The six cases
are `gson-02`, `gson-08`, `lang-21`, `lang-10`, `lang-11`, `lang-01`.
Reject the family for fewer than two misses. Separately check report delivery
on one fresh pair per project using its smallest case by total shortest distance,
`gson-10` and `lang-37`. If the task or report contract is infeasible, document
the cause before changing the design. Discard all screens and tracers.

For an admitted comparison run one fresh pair per case in the table's order,
source first on odd positions, Kast first on even positions. Use the same
[paired analysis](ci-routes.md#admission-and-comparison). Report each project,
the combined 18-pair Java comparison and the cases outside the screen separately.
Keep the Kotlin study separate. This tests transfer across two libraries within
a bounded workload. It cannot estimate the effect on all Java projects.

## Rebuild and replay

From this directory prepare a new absolute `RUN` with
`python3 overload_workspaces.py "$RUN"` on JDK 25. Use JDK 21 for
`python3 impact_session.py rebuild-java "$RUN"`. The second command checks the
clean trees and regenerates both graphs from Java sources and dependency jars.
The [Gson](cases/routes-gson.tsv) and [Commons Lang](cases/routes-lang.tsv) keys
must match byte for byte. No Kast query is involved.

```sh
export REVIEW_CHECKOUTS="$RUN/work"
python3 impact_session.py --routes controls --java --out "$RUN/controls.tsv"
ROUTE_SUBMISSIONS="$RUN/controls.tsv" promptfoo eval \
  -c promptfooconfig-java-routes.yaml --no-share --no-cache --no-write --max-concurrency 1 \
  --filter-pattern '^(gson-(02|08)|lang-(21|10|11|01)) '
```

The [six control defects](ci-routes.md#reproduce-the-grader) gave six passes
and six failures in Promptfoo 0.127.0 with zero errors. The expected exit
code is 100. These are fabricated control responses. To run a real case,
use the same [shell procedure](ci-routes.md#reproduce-the-grader), passing
the Java case name. Run `route_report.py TABLE --phase screen --java 0 0` on
the six source rows. For the two-project tracer or comparison, replace the
phase and pass the measured setup times in milliseconds for Gson then Lang.

## Screen outcome

**Retire this Java family.** In [six fresh source sessions](java-routes-screen.tsv)
Sol 6.2 low delivered all 4,163 shortest proofs with no extra or missing
tests. No cases qualify for the 18-pair comparison. The independent timing
tracers remain separate.

| Project and set | Correct proofs | Shell calls | Seconds |
| --- | ---: | ---: | ---: |
| Gson 02 | 1,031/1,031 | 14 | 122.260 |
| Gson 08 | 851/851 | 14 | 129.353 |
| Commons Lang 21 | 288/288 | 18 | 230.065 |
| Commons Lang 10 | 399/399 | 21 | 153.415 |
| Commons Lang 11 | 395/395 | 19 | 211.493 |
| Commons Lang 01 | 1,199/1,199 | 13 | 206.394 |

The shell exposed the system Java 21 runtime libraries in `/usr/lib`.
Each participant wrote a Java helper that used compiler APIs to analyze
the sources. They had no access to the grader, dependency cache or answer
key. The source condition allowed scripts and local tools throughout.
Those libraries made even the 1,044 four-call explanations tractable.
The Kotlin compiler was outside the participant shell. The languages have
different baselines. A separate local usage check shared this machine
during calibration.

The six runs on 29 December 2026 verified main
`c800d9fabdf1c1fead152731b0f101742313529b` and Kast `0.0.6297`
before preparing the source shells. Promptfoo 0.127.0 returned six passes,
zero failures and zero errors.

The screen exposed the runtime without the Debian configuration file
that its Java launcher expects. Participants could supply their own
configuration in the private scratch directory. After a [direct launcher
check](compiler-access.md#check-tool-access-before-opening-an-assignment)
we mounted the standard `java.security` file read-only for both arms of
the Java timing tracers. The screen answered the admission question
despite this inconvenience. Keep its times separate from the tracers.

```sh
python3 route_report.py java-routes-screen.tsv --phase screen --java 0 0
ROUTE_SUBMISSIONS="$PWD/java-routes-screen.tsv" promptfoo eval \
  -c promptfooconfig-java-routes.yaml --no-share --no-cache --no-write --max-concurrency 1 \
  --filter-providers source --filter-pattern '^(gson-(02|08)|lang-(21|10|11|01)) '
```

## Two fresh timing pairs

**Both arms solved both Java tasks with the compiler available.**
The four participants wrote Java compiler helpers, and the two with
Kast also wrote code to read the reports. Within each pair the
[submitted files](java-routes-tracer.tsv) had identical SHA-256
digests. Each arm delivered all 564 shortest proofs with no extra
tests. Promptfoo 0.127.0 returned four passes and zero errors.

| Set | Proofs | Source seconds | With Kast seconds | Included query seconds | Additional startup seconds |
| --- | ---: | ---: | ---: | ---: | ---: |
| Gson 10 | 355 | 119.656 | 189.404 | 20.931 | 44.685 |
| Commons Lang 37 | 209 | 172.042 | 183.569 | 20.566 | 48.486 |

The [ten walks](java-routes-tracer-queries.tsv) took 41.497 seconds.
Three complete reports supported 150 decisions. Partial walks alone
supported 398 more. A shortest path was missing for one Gson test and
15 Commons Lang tests under the [matching rule](ci_routes.py).
A participant could recover all of those paths this time.

Even with ready workspaces, [delivery](java-routes-tracer-cases.tsv)
took 372.973 seconds with Kast against 291.698 with source, 28% longer.
Adding the two measured workspace waits raises the difference to 60%.
The Commons Lang agent with Kast saved seven shell commands and nine
seconds in the shell, less than the 20.566 seconds spent generating its
reports. On Gson the Kast agent spent more time both in the shell and
overall. These checks use a single pair per project. They cannot tell
us what a typical Java task costs. No model charges were available.

We ran fresh Sol 6.2 low sessions one at a time on 29 December 2026.
Source launched first on Gson, Kast first on Commons Lang. Both pairs
used main `3f8b5612a2c8761052108eeafa6cec6203393f06`, Kast
`0.0.6318`. These tracers close the Java study and contribute no cases
to the Kotlin comparisons.

```sh
python3 route_report.py java-routes-tracer.tsv --phase tracer --java 44685 48486 \
  --queries java-routes-tracer-queries.tsv
ROUTE_SUBMISSIONS="$PWD/java-routes-tracer.tsv" promptfoo eval \
  -c promptfooconfig-java-routes.yaml --no-share --no-cache --no-write --max-concurrency 1 \
  --filter-pattern '^(gson-10|lang-37) '
```
