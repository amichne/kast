# Can an agent split overloaded APIs without missing or misdirecting a call?

## Plan frozen on 29 December 2026 before the first agent run

The [ten-signature review](package-review.md) left little room for Sol to improve.
Here the team offers new, explicit names for selected overloads and keeps the old API working.
The deliverable is an edited test tree. A passing build can hide a missed call or a switch to
a compatible but different method. Both count as failures.

### Population

The [compiler key](cases/overloads.tsv) covers 28 separate migrations in Gson 2.11.0 and
Apache Commons Lang 3.18.0. Together they select 240 declarations and 3,096 invocation
tokens while leaving 3,061 calls of eligible same-name methods unchanged. Other namesakes
outside that count must also remain untouched. Five batches have multiple selected calls on
one line. No test token is a required edit in two cases.

Use the exact [upstream commits and disposable Gradle builds](overload_workspaces.py).
Both arms see the same production and test sources. Gson runs on the classpath with its
version constant generated from the template. Neither upstream build scripts nor upstream
test execution are part of this exercise. The proposed API splits are synthetic. The
consumers and their overload resolution come from real projects.

1. [javac](ApiBindings.java) resolves the entire tree with annotation processing off.
   Abort on a compiler error. Match direct invocations to their actual executable elements.
   Keep public methods with bodies that are static, final or in final classes, excluding
   deprecated methods and annotated overrides. Leave out methods with unqualified test
   calls, since those might require import edits. Do not touch method references.
2. [Group](overload_oracle.py) by project and name. Rank methods with callers by distinct
   test path and line count, then by declaration file and line. Set aside the highest-ranked
   method that allows a valid batch from the first ten others. At least one selected method
   must have its arity. Require over four declarations and over 56 distinct combinations of
   declaration, test path and line. Keep every qualifying name. Count each invocation column
   separately when grading, even on the same line.
3. Name each alias from its method and parameter types, adding the owner to resolve collisions.
   Copy the entire definition under that name in a private grading build. Compile the original
   suite against the expanded API and compile every expected patch before admitting the family.
   This step uses no Kast answers.

### Screen and comparison

Use fresh Codex `gpt-6.2-sol` sessions at low effort. Give each one only its private shell
path and the same instruction to read `task.txt`, work independently within 25 minutes and
submit once. Scripts can edit files directly. There is no answer-size limit. Source alone
has Bash, ripgrep, Git, Python and the checkout's sources. Bubblewrap hides network access,
the grader, build artifacts, credentials, Git history, Kast and other episodes in this shell.
The agent is instructed to use only this shell. The runner does not control the parent service.
Only the test copy and scratch files are writable.

- Screen a quarter of each project, rounded up, ordered by SHA-256 of `split-20261229:`
  followed by the case ID. Start with `gson-fromJson`, then `lang-toPrimitive`,
  `lang-getInstance`, `lang-subarray`, `lang-removeAll`, `lang-contains` and `lang-accept`.
  Use source only. Apply the [corpus rule](corpus.md#admit-a-task) to the whole family.
  With seven observations and 28 cases, at least two misses are needed for the optimistic
  minimum of six divided by the miss rate to fit. No miss rejects the family.
- Use one fresh pair on `gson-fromJson` as a tracer. Exclude this and all screen runs from the
  comparison. A failed control or infrastructure fault must be fixed before scaling.
- If admitted, run both arms in new sessions on **all 28 cases**, ordered by project and
  case ID. Alternate which arm starts first, starting with source. Keep the first complete
  pass as the primary comparison. A repeat with reversed order is a stability check on the
  same cases. Do not pool repeated observations as independent cases.
- The Kast arm additionally receives the unmodified `kast uses --json` responses for the
  listed declarations scoped to `src/test`, including partial answers, and brief field
  instructions. The reports supply file and line. The agent still has to resolve multiple
  calls on one line and edit the correct token. This measures a workflow that gives an
  agent a report up front. It does not measure voluntary tool adoption or compare with
  another IDE. Query errors, timeouts and bad answers must be distinguished from each other.

### Endpoints

The primary endpoint is **one exact patch per case**. Reversing all alias substitutions must
reproduce every original byte, and all original file, line, column and target combinations
must match the independent key. Run the same [Promptfoo assertion](promptfooconfig-overload.yaml)
for both arms. Compare the discordant pairs by the exact two-sided McNemar test at 0.05.
Count each whole case once. Report counts by project because the 28 names share just two
projects, some files overlap, and similar methods such as `min` and `max` are correlated.

Report omissions, extra edits, unsupported changes, exact declarations and compilation
separately. A misdirected edit counts once on each side. Recompile changed tests from
validated substitutions on trusted source. Never execute agent code in the grading build.
A timeout or no submission fails the case and costs the full allowance. An infrastructure
failure or changed input invalidates the session and requires a recorded replacement.

Charge the elapsed time from opening the task through submission, plus the serial query time.
Show the cold workspace wait separately and add it once per project in a cold-start sensitivity
check. Report total time across attempts divided by exact patches, the paired median and the
subset where both succeeded. Shell commands and output bytes are diagnostics. For tokens or
dollars require full session receipts. Keep the [historical price study](productivity.md)
separate from new results.


## Outcome

**Reject this family for a correctness comparison.** In the [screen](overload-screen.tsv),
Sol with source alone delivered all seven patches exactly. All 879 invocation tokens across
61 declarations were right. No other bytes changed. The aggregate time from opening the
tasks through submission was 305.0 seconds, with a median of 27.1 seconds. The installed
Java runtime supports running a source file and the compiler API. On Gson the baseline
agent wrote its own compiler analysis. This capability was available to both arms.
We did not run the other 21 cases on agents.

Both fresh sessions on the [Gson tracer](overload-tracer.tsv) made all 158 required edits and
compiled. With a ready workspace, Kast cut the observed time for this one patch by 49%.
The result reversed when charging a cold start.

| Workflow | Agent seconds | Report seconds | Ready workspace | Including first wait | Shell commands |
| --- | ---: | ---: | ---: | ---: | ---: |
| Source | 97.08 | 0 | 97.08 s | 97.08 s | 9 |
| Source + Kast | 31.00 | 18.32 | 49.32 s | 119.32 s | 5 |

The initial Gson workspace wait took 69.995 seconds. All ten queries reported complete.
The extra time covers the actual serial CLI invocations, including process startup.
Neither workflow time includes preparation of the shared fixture, agent dispatch or hidden
grading. The shell clock runs from the first task read to submission. Times depend on the
machine, load and service. This one pair is a harness check. It cannot establish a typical
saving, an improvement in accuracy or a dollar price.

The comparison used Kast 0.0.6291 on main `383b4a33fff0186a2acaa1cc7e6c84be993f1ff8`.
The [plan and key](https://github.com/amichne/kast/tree/e6e347ed6fd081a8bbeebcf75f15095300e176b6/experiments/answer-truth)
preceded the first task read. Two dispatches for `lang-removeAll` stopped before opening the
task. The replacement had the same unopened shell. We confirmed the provenance of the
local launcher for the tracer agents before task access. There was no discarded answer.
The agent service provided no billing or token receipts.

### Replay without a model, checkout or Kast

Use Python 3.12, Node 22 or newer and Promptfoo 0.127.0 on the path. Run from this directory.
The tables contain every submitted substitution, the task digest, the revision and the
timing inputs. The provider reads the submitted edits. The assertion independently compares
them with javac's binding sites.

```sh
python3 overload_report.py overload-screen.tsv --phase screen
python3 overload_report.py overload-tracer.tsv --phase tracer
export PROMPTFOO_PYTHON="$(command -v python3)"
OVERLOAD_SUBMISSIONS="$PWD/overload-screen.tsv" promptfoo eval \
  -c promptfooconfig-overload.yaml --no-share --no-cache --no-write --max-concurrency 1 \
  --filter-providers source --filter-pattern '^(gson-fromJson|lang-(toPrimitive|getInstance|subarray|removeAll|contains|accept)) '
OVERLOAD_SUBMISSIONS="$PWD/overload-tracer.tsv" promptfoo eval \
  -c promptfooconfig-overload.yaml --no-share --no-cache --no-write --max-concurrency 1 \
  --filter-pattern '^gson-fromJson '
```

Promptfoo returned 7/7 and 2/2 with zero errors. To check the assertion, use
`python3 overload_session.py controls --out controls.tsv` and replay that table with
`--filter-pattern '^gson-(add|get|fromJson) '` for both arms. These six synthetic inputs
use the provider labels only to route examples. They are never agent measurements.
The three exact patches passed. The omission, swap and collateral edit failed, even though
the omission and collateral edit compiled. The expected exit status is 100.

### Rebuild and collect

With JDK 25, Gradle dependency access, Git, Bubblewrap and ripgrep, choose a new absolute
directory in `RUN`. From this directory run

```sh
python3 overload_workspaces.py "$RUN"
export REVIEW_CHECKOUTS="$RUN/work"
python3 overload_session.py prepare --run "$RUN/tracer" --case gson-fromJson \
  --arm source --model gpt-6.2-sol-low
```

The first command fetches the pins, checks the source trees, compiles all expected patches
and rejects any difference from the checked-in keys. Use `--sources DIR` to read pinned
blobs from local clones. The second Python command verifies the installed main build and
prints the private shell path. Give a fresh agent that path, ask it to read `task.txt` first
and work by sending Bash commands to the shell's standard input. Have it invoke the same
path with `--submit` exactly once to close the session. Prepare the separate `--arm kast`
episode after timing `kast workspace wait --workspace "$REVIEW_CHECKOUTS/gson"`. Then run

```sh
python3 overload_session.py collect --run "$RUN/tracer" --api "$RUN/api" --out "$RUN/tracer.tsv"
python3 overload_report.py "$RUN/tracer.tsv" --phase tracer
```
