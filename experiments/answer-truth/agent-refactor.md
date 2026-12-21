# Do two renames survive a real build?

**After feedback, both tool sets produced the same number of verified changes.** Luna finished
15 of 18 tasks in each group. Sol finished all 18 in each group. Before feedback, Luna had
14 correct first edits with Kast and 12 with source tools alone. Both runners produced less
inspection output with Kast on most tasks. One very large search inflated Sol's total reduction.

Unlike the [review](agent-replication.md), this [trial](agent-refactor-plan.md) gave agents
no candidate edits. Each had to find every call and callable reference to two distinct
functions with the same name. A line editor applied their decisions to Kotlin source. On
failure, agents saw the editor problem or a bounded build diagnostic and could try once more.
Both groups had the same source tools. One also had optional Kast and a short example.

## Verified changes on 20 December 2026

Each row compares **source → optional Kast**. A task passes only when the patch matches the
intended edits to both declarations and all their uses, compiles, and passes the original
540 tests of `:relation:contract`. First and final answers are two observations of the same
session. Successful first edits were final. No successful build changed the wrong sites.

| Runner | First pass / 18 | Repaired | Final pass / 18 | Source only | Kast only | Ties |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Sol 6.2 low | 18 → 18 | 0 → 0 | 18 → 18 | 0 | 0 | 18 |
| Luna 6 high | 12 → 14 | 3 → 1 | 15 → 15 | 2 | 2 | 14 |

The last three columns compare **final** success, the primary outcome. The two-sided exact
McNemar p-value and Holm-adjusted p-value were both 1 for each runner. This sample does not
establish equivalence. On Luna there were only four pairs with different final outcomes.
The functions share a module and some source files.

The [72 first attempts](agent-navigation/refactor-first.tsv), [72 final submissions](agent-navigation/refactor.tsv)
and [build outcomes](agent-navigation/refactor-builds.tsv) retain all assigned sessions.
Luna used Kast in 18 of 18 sessions with access. Sol used it in 17 of 18. All 70 semantic
commands exited successfully. These runs used the official Kast 0.0.5696 installation and
a clean checkout of Kast at the same [main revision](https://github.com/amichne/kast/commit/eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d).
The local help and formatter changes were absent from that installation.

### What changed after feedback?

Luna saw four editor rejections and two compiler failures with source. With Kast it saw
three rejections and one compiler failure. Both groups ended with two compiler failures
and one unapplied edit. Three examples illustrate the different outcomes.

* On `invocation`, Luna with Kast missed `evidence::invocation` at
  `CallbackSupplierReadmission.kt:224`. The compiler pointed to the line and Luna fixed it.
  The source session passed on the first try.
* On `edge`, both first attempts missed `evidence::edge` at line 21 of the same file.
  The source session got a compiler diagnostic and fixed it. The Kast session also included
  declaration lines. The editor rejected those before compilation. The agent removed them
  and the resulting patch failed on the missed reference.
* Both Luna sessions failed on `parse`. The final Kast answer used `A:` and `B:` and
  grouped lines like `ValueFlowStep.kt:47,235`. Reading the groups by hand recovers all
  19 intended locations, but the editor requires one `File.kt:line` per location. A
  diagnostic reader preserves malformed input for analysis. It gives no credit for a
  rejected format. The source-only revision reached the compiler with incorrect locations.

The other differences were `canonicalProjection`, where only the source session passed, and
`site` and `belongsTo`, where only the Kast sessions passed. Each comparison uses the
original submission and, where supplied, its one revision. There were no rerolls.

## Inspection output

The table counts the complete output of the inspection commands in `o200k_base` tokens,
before any client truncation. The first four columns after the runner compare source
with optional Kast. The last column counts tasks with less output in the Kast group.

| Runner | Inspections | Before first edit | Total tokens | Median per task | Less output |
| --- | ---: | ---: | ---: | ---: | ---: |
| Sol 6.2 low | 66 → 76 | 1,225,917 → 332,070 | 1,225,917 → 332,070 | 16,031.5 → 12,750.5 | 16 / 18 |
| Luna 6 high | 84 → 85 | 460,700 → 180,050 | 461,345 → 180,050 | 14,098.5 → 3,796.5 | 17 / 18 |

Total inspection output fell **72.9% on Sol and 61.0% on Luna**. The Sol source session on
`of` produced 864,274 tokens, including 850,193 from one command. Dropping that pair left
a 12.2% reduction. Dropping each pair in turn gave reductions of 12.2–77.2% on Sol and
52.9–70.4% on Luna. These observations describe how much text the tools produced.

Editor and build feedback added 288 → 288 tokens on Sol and 651 → 497 on Luna. Including
task prompts, all submissions and that feedback gave reductions of 72.4% and 59.7%.
The count excludes arguments, launch messages, reasoning and other conversation. It
cannot tell us how many tokens the model read, how much the session cost or how long
another run would take. Identical patches reused a build, so latency comparisons would
also depend on the order of submissions.

## Controls and follow-up

The [18 tasks](agent-navigation/refactor-packets.tsv) cover 36 declarations outside the previous
review. They span 163 calls and 20 callable references in 42 files. Six tasks contain callable
references. For each pair the editor added `ForA` to one function's name and `ForB` to the other.
Each Kotlin basename is unique in this source tree. The [editor correction](agent-refactor-plan.md#editor-correction-before-the-first-session)
handled one implicit receiver label before any participants started. All 18 reference edits
passed. A control that left the call at `RepresentationSourceConservationTest.kt:52` unchanged
failed compilation.

The participants produced 24 distinct applicable patches across both attempts. Eighteen
matched a reference patch. Six failed compilation. A fresh checkout reproduced all 24
outcomes, the missed-call control and the original failure on the receiver label. All
test identities, pass or fail results and bounded compiler messages matched.

After all sessions, we looked up each of the 36 declarations with and without `--json`.
Both formats matched the compiler on all 163 calls and 20 callable references. These
lookups cannot recover what each agent saw. The participant receipts record command
families, exit status, byte counts and token counts.

```sh
kast uses --name NAME --file PATH --line LINE --relation-in kotlin/engine/relation/contract
```

The old text for `edge` began with zero sites and listed three references separately.
The local recipe now starts with “Uses: complete, 0 sites and 3 callable references.”
All 36 local JSON results matched those from the installed version byte for byte.
For a rename, check both `uses` and `callable_reference_sites` in JSON, inspect omitted
labels in source and run a build. The formatter change follows the trial. Its effect
on agents remains unmeasured.

## Regrade the recorded sessions

Work in `experiments/answer-truth` with Python 3.12 or newer. Use an absolute directory outside
the repository for `ROOT`. Put a clean copy of Kast at
`eb0d30c4c03b6ad2b5b928fc8c6ad0506fec284d` in `$ROOT/kast-target`.
These commands verify the selection and the identity of every patch without running Gradle.
Each build record gives the session, first hash and outcome, final hash and outcome, then
the number of feedback tokens. An editor rejection has `unapplied` in place of a hash.

```sh
python3 agent_refactor.py --checkout "$ROOT/kast-target" --plan > "$ROOT/pairs.tsv"
cmp agent-navigation/refactor-packets.tsv "$ROOT/pairs.tsv"
python3 agent_refactor_report.py --checkout "$ROOT/kast-target"
python3 agent_refactor.py --checkout "$ROOT/kast-target" --prompt refactor01 kast
python3 agent_refactor.py --checkout "$ROOT/kast-target" --reference refactor01 |
    python3 agent_refactor.py --checkout "$ROOT/kast-target" --patch refactor01
```

To check the source of the answers, follow the [compiler procedure](agent-replication.md#reproduce-the-compiler-inventory).
The same three warning logs also identify callable references outside that earlier review.

```sh
python3 agent_replication.py --checkout "$ROOT/compiler" --unused-references "$ROOT/markers" > "$ROOT/unused.tsv"
cmp agent-navigation/refactor-references.tsv "$ROOT/unused.tsv"
```

## Repeat the builds

Use a separate clean disposable copy of the same revision in `$ROOT/compiler` with JDK 25 at
`$ROOT/jdk25`. These commands first run the unmodified suite and put a copy of its JUnit XML
outside the checkout. Later builds run offline. Use the same Gradle home for both steps.
When using separate caches, the grader looks for `builds/gradle-home` and `builds/gradle-cache`
under the grading root. The latter is the read-only dependency cache.

```sh
set -eu
export JAVA_HOME="$(cd "$ROOT/jdk25" && pwd -P)"
mkdir -p "$ROOT/builds/baseline"
(cd "$ROOT/compiler" && ./gradlew --max-workers=1 :relation:contract:test --rerun)
cp "$ROOT"/compiler/kotlin/engine/relation/contract/build/test-results/test/TEST-*.xml "$ROOT/builds/baseline/"
python3 agent_refactor_report.py --qualify "$ROOT" > "$ROOT/controls.tsv"
python3 agent_refactor_report.py --rebuild "$ROOT" > "$ROOT/replay.tsv"
```

The first qualification row must fail compilation. Each of the 18 reference edits must pass.
Replay then checks every submitted edit and stops if a build outcome or hash changes. Each
hash gets one folder under `$ROOT/builds`. The grader reuses an existing result only for the
same patch and source revision. Start in a fresh root to force a new build of every diff.

## Collect another run

Use a new root, warm the participant Host and qualify the controls before asking agents.
Follow the [session procedure](agent-navigation.md#regrade-and-repeat) with a fresh main
and matching installed version. If using custom Gradle paths, point `$ROOT/gradle-home` and
`$ROOT/gradle-cache` at the Host's resolved paths. Set `KAST_CHECKOUT` to a Kast checkout
with the main remote. Use the generator below for each packet in order, from `refactor01`
to `refactor18`. Give each participant only its assigned task and the path to its own
`look` executable. This is a cooperative interface for trusted agents.

```sh
python3 agent_batch.py refactor01 --verify-host --root "$ROOT" --kast-checkout "$KAST_CHECKOUT"
```

After all four sessions on each task, collect the whole stage once. The output directory must
be new. Install the [locked tokenizer](package-lock.json) with `npm ci --ignore-scripts`
before collecting live observations.

```sh
python3 agent_refactor_report.py --collect "$ROOT" --data "$ROOT/new-observations"
python3 agent_refactor_report.py --checkout "$ROOT/kast-target" --data "$ROOT/new-observations"
```
