# Can agents finish a Kotlin repair with less text?

> **Enrollment stopped on December 21.** The [release-sized study](agent-long-task-plan.md)
> supersedes further short runs. Preserve this plan for the record. The
> [repair results](agent-repairs.md) separate the 288 submissions on 16 complete
> issues from 12 on the extension and eight earlier pilot submissions.
> The fresh repeats, wording and feedback comparisons and new project
> screens below did not run.

The earlier [caller reviews](agent-studies.md) left no room for Sol to improve on
correctness. Here an agent must edit production Kotlin in a private checkout.
A second checkout builds the submitted patch and runs tests that the agent cannot see.
The agent can solve the problem differently from the original author.

This is a development study with fresh Codex sessions. The [Pi study](../natural-tasks/README.md)
has a different harness, model pair, task sampling frame and billing measure. Keep the
two studies separate.

## Selection and controls

Use real changes proposed after each pinned checkout. Backport one change at a time to
a common tree. This keeps the full project and its build available to both tool sets.
These are reconstructed requests. The earlier tree can differ from the parent of the
upstream change. The participant never sees the later commit, its tests or its diff.

* [http4k at 3200e8730](https://github.com/http4k/http4k/tree/3200e87303028fd098792f49eca11711aa678037).
  Screen all later changes touching production in the core module through December 17
  and selected changes in related modules with local tests. The development tasks are
  conditional GET and cache expiry. The six main candidates cover SSE shutdown, mapped
  lens errors, configuration lists, S3 event parsing, fake DynamoDB validation and
  delivery of raw mail by fake SES.
* [KotlinPoet at 0db3e0860](https://github.com/square/kotlinpoet/tree/0db3e0860028d4145411dae5dbf7179d0dbfc8ee).
  Screen subsequent changes in the KotlinPoet source tree through December 16.
  Keep changes where code and JVM tests apply to this tree. The twelve candidates
  cover builder comments, annotation order, expression indentation, line breaks in
  strings, the default package, trailing newlines, companion extensions, typed copies,
  throws documentation, context names, import aliases and enum bodies.

Require a failure on the starting code and a passing reference build. A missing API can
make the test compiler fail. Record that separately from a failing assertion. Check the
cause of a red build. Dependency, harness and unrelated failures do not qualify a task.
Keep a record of excluded cases. Do not replace cases using participant outcomes.

Limit changes to the relevant module and prerequisites. Before agents see a task, record
any adaptations and freeze its prompt and checks. For example, the mapped lens tests add
coverage of all 29 type labels, and the enum case omits companion blocks missing from
the earlier version. The alias regression needs a timeout because the original code can
loop. Test local fakes only. Never send mail or call a cloud service.

## Participants and tools

Each main task has three rounds. Each round has six fresh sessions. Run
`gpt-6.2-sol` at low and `gpt-6-luna` at high separately. Rotate the order of the
three conditions across rounds. Reverse the initial order across runners and alternate
which runner starts. No session receives a prior attempt or a grade.

| Condition | Instruction |
| --- | --- |
| Source | Use the checked-out project and ordinary shell tools. |
| Optional | Add a short guide to the available Kast queries. Use is optional. |
| Requested | Ask for at least one relevant semantic query. The agent chooses how to investigate, which query to make and how to edit. |

The first pilot offered Kast. Neither agent offered it made a query before its first
check. The second pilot asked for a query. Keep both development tasks out of the main
comparison. Comparing assignments avoids choosing only agents that found Kast useful.
Retain non-use, partial results, command errors and unsuccessful patches.

For each round fetch Kast main and check the revision of the installed product, reported
version and loaded version. Probe the prepared Host. Record the source and tool revisions.
Keep a different tool build separate if main advances.

The shell has no network access. The original tree is visible and each participant
has private editable production files. Only the treatment interface exposes Kast.
Queries run against the clean starting tree. The shell shows the agent its own edits.
Use up to 68 operations, including searches and edits, and at most two build checks.
The public check compiles production or runs selected existing tests. It never runs the
withheld tests. The task states which check is available. The grading checkout accepts
only the final production diff. Public checks, revisions and control builds are not extra
participants.

## Outcomes and analysis

1. Verified completion requires a submitted patch, successful compilation and a pass
   on all required test identities. Require the reference test inventory, preserving
   only existing skipped identities. Use the selected http4k suites and the full
   KotlinPoet JVM suite. Missing submissions and broken changes fail. Infrastructure
   errors require investigation and regrading of the same patch.
2. Count the measured exchange with `o200k_base`. Count the assignment and task,
   normalized commands and their input including edit scripts, the response text
   including diagnostics, and the final acknowledgment. Limit each tool response to
   a head and tail when it exceeds 12,800 bytes. Record clipping and count the
   returned text. This differs from the earlier pre-truncation inspection totals.
   Exclude the hosting system, wrapper syntax, repeated context, private reasoning
   and polling. No provider token receipts are available. This measures text in the
   task interface and cannot establish cost or speed.

For each runner, the primary comparison is requested Kast use against source.
Compare the fraction completed and the geometric mean text ratio. Weight each task
equally. For each task take the difference of completion counts across the three
attempts, and for text take the mean paired log ratio across those attempts. For a
direction check use the exact two-sided sign test across tasks, ignoring ties.
For text, compare the products of the three integer counts so equality is exact.
Apply Holm adjustment to the four primary tests, two measures for two runners.

Report optional access, query uptake, individual projects, prior public checks,
both-success pairs and failure types descriptively. A task can share source files
with another task. Sign tests assume independent task directions. Repeats cannot
supply additional independent tasks. Lower text on unsuccessful work is not
evidence of more efficient completion. Do not claim equivalence from a tie or
generalize beyond the observed projects and runner settings.

## Fresh runs on the issues Sol missed

Added on December 20 after the two pilots and the first stream submissions.
The pilots tied on completion. The first requested stream investigations used
`find NAME`, which lists paths and counts by default. A local trial with
`--fields lines,tests` returned the two relevant test lines in that module.

After grading each project, select **every issue where at least one of the
three source-only Sol attempts failed**. Use only that rule for selection.
Keep the original 18-issue comparison intact. Reusing the first three source
attempts would give the next treatment an artificial advantage.

On the selected issues run three new rounds with the same two runners, task
wording, budgets and verifier. Include a fresh source group, a repeat of the
original requested group and a new requested group with guidance on reading
examples and limiting results to the module. This last group takes the slots
previously used for optional access. Keep the original issue numbers for the
rotation. No participant receives a previous patch, grade or failure diagnosis.

Compare each requested group with the fresh source group and with each other.
Report completion, paired exchange ratios and actual uptake descriptively,
with a separate breakdown for pairs where both succeeded. This is an
exploratory comparison on a deliberately selected sample. It is separate from
the four primary tests above.

## Independent screen for harder changes

Added on December 20 while grading the first six main issues, before enrolling
any of these additional issues. Sol was still completing every source-only
attempt on the first two main issues. In the third issue it had passed both
of its graded source attempts. A common name had caused six rejected lookups
on issue two. A library type had led to three partial lookups on issue four.
On issue five, one broad request reached the 180-second limit.

Use two earlier snapshots of KotlinPoet. This lets us evaluate work on larger
APIs that already exist in the main study's source. Look at first-parent
changes in the module from [April 2025](https://github.com/square/kotlinpoet/tree/0df47ed8ec4e9e061bde6fdc2628a514ec075a29)
to [the second snapshot](https://github.com/square/kotlinpoet/tree/8043fff840f2f605fed7a4f23f2d4e30634ad502)
and from there through [the import fix](https://github.com/square/kotlinpoet/commit/03fd315eedfbeda38f61bbc604d34228aa57c49d).
Keep independent changes with at least 20 added or deleted lines in common
and JVM production code combined and at least one JVM behavioral test.
Exclude changes already in the main study, a follow-on to context parameters
that needs the first change, and a deprecation whose test changes only suppress
warnings. The companion block fix uses one line of patch context to apply
across a change to a nearby deprecation message.

- The first snapshot covers context parameters, reflection on recursive type
  bounds and the conversion of multiline functions to expression bodies.
- The second covers annotations on types, backing fields, multi-field value
  classes, equality of recursively bounded type variables and companion blocks.

Use the Gradle setup from the main study's KotlinPoet revision to build both.
Check the Git tree ID of `kotlinpoet/src` against each upstream snapshot. The
older suite also needs Truth 1.4.5 and two test-only [warning suppressions](https://github.com/square/kotlinpoet/commit/9c866ffbda5d3f0ecabfe544c13f2614daec0fde)
for explicit Java types. The initial JVM suites passed 890 and 929 tests
respectively, each with 40 skips. Apply the same control and verification
rules as in the main study. Record any issue that cannot pass the controls.

First run three source-only attempts for **each** runner on every qualified
issue. Select every issue with at least one failed Sol attempt. Keep the
selection runs separate from the comparison. For each selected issue, use
three fresh rounds of both runners with these conditions.

1. Source tools alone.
2. Requested use with the guide to reading examples from the earlier follow-up.
3. Requested use with a shorter guide. It names the editable module, asks
   for an existing project symbol and shows `--fields lines,tests --max-uses 3`.

Rotate the conditions within each runner as above. Use the same public
compilation check, budgets, hidden JVM suite and text measure for all three.
Compare both guides against fresh source attempts and one another. Report
these data descriptively, separately from the original sample and its
follow-up. The shorter guide changes several things together. We cannot
attribute a difference to the output limit alone.

## Additional checks before each issue's first session

The issue text defines the behavior to grade. Add cases where a test copied
from upstream would leave a specified behavior unchecked. Qualify each set
before the first assignment on that issue. Keep earlier controls even when
a reference fails. Reuse the unchanged original build when only the
reference implementation needs a correction.

| Issue | Examples beyond the upstream checks |
| --- | --- |
| S3 event parsing | A nested value or null before a known field, multiple records |
| Raw mail | Explicit sender or destination takes precedence, Bcc alone |
| String line endings | Separate carriage returns and line feeds, bare carriage returns inside raw quotes |
| Trailing newlines | Contents of string and template arguments, preserving normalization of literal code |
| Throws documentation | Java, Kotlin and ClassName overloads, replacement and builder independence |
| Import aliases | Three colliding members when the full alias is already taken |
| Context parameters | Calls through the shared builder, independent built values |
| Recursive reflection | Follow a self bound and follow two mutual bounds back to the original name |
| Backing fields | A redundant field type, imports needed only by an initializer |
| Value classes | Every parameter, different property order |
| Recursive equality | A different second bound, mapping with a mutually recursive key |
| Companion blocks | Copying a tagged block without changing the original |

On the earlier KotlinPoet source, the [upstream reflection change](https://github.com/square/kotlinpoet/commit/90a3132fb1f30a63e1f8c29aecc6f31b8804796f)
stopped the overflow and passed its original test. It failed both added
checks. On this backport, the compiled call to the public factory replaced
the initially empty bounds with `Any?`. Populating the original list later
had no effect. Test a corrected reference that retains the live list using
a constructor inside the companion. Keep the request, original code and
three regression tests fixed. The result concerns this backport and build.

Alongside the planned comparisons, describe how often an issue has **both**
more verified repairs and less text across its three rounds. Show the other
combinations too. Also divide all measured tokens in a condition, including
failed attempts, by its verified count. Leave the value undefined if none
verified. Both summaries are descriptive additions made during the http4k
runs. The four primary tests and issue selection rules stay the same.

## Compare JUnit parameters across JVMs

The first KotlinPoet grading run on December 20 stopped at the inventory
check after all 964 required tests passed. The 40 skips matched. JUnit
includes a builder's default object string in each of 42 names in
`com.squareup.kotlinpoet.TaggableTest`. The hexadecimal identity changes
when a new JVM creates the builder.

Preserve the raw JUnit strings and the original digest in the run receipts.
For comparisons, remove only the `@` and one to eight lowercase hexadecimal
digits after a known builder class name in these parameterized names.
For example, compare `javaClassParamFlow[com.squareup.kotlinpoet.FunSpec$Builder@88ac4][jvm]`
using `javaClassParamFlow[com.squareup.kotlinpoet.FunSpec$Builder][jvm]`.
Keep the suite, method, parameter type, target, occurrence count and outcome.

The six methods are `builderShouldMakeDefensiveCopy`, `javaClassInkClassOut`,
`javaClassParamFlow`, `kclassInJavaClassOut`, `kclassParamFlow` and
`missingShouldBeNull`. The seven builders belong to `AnnotationSpec`,
`FileSpec`, `FunSpec`, `ParameterSpec`, `PropertySpec`, `TypeAliasSpec` and
`TypeSpec`. Use this rule for every KotlinPoet inventory, including controls.
The first submission matched all 1,004 entries with this interpretation.
No patch or test was changed.

## Sensitivity to the issue mix

Added after the first six http4k issues and the first formatting
submissions. As a descriptive check, omit one issue at a time and recompute
the comparison for that runner. Remove all three rounds from both groups.
Report the range of changes in verified counts and in measured tokens. A
range spanning zero means a single omission can change the direction. The
range describes these issues only. Keep all observations for the four main
tests and the follow-up selection rules.

## Did the query lead to a relevant file? Did the patch preserve earlier behavior?

Two diagnostics added after the first KotlinPoet grades address these
questions. Neither changes the score, assignment or selection rule.

* For each Kast command before the first public check, except help, record
  any complete path in the visible reply to an existing Kotlin or Java file
  changed by the reference. Separately count paths shown as declarations or
  uses in successful, complete `find` or `uses` output. Exclude text matches,
  ambiguity lists and source snippets from this second count. If a response
  was clipped, require another visible result heading before counting sites
  in the tail. Record which of these paths the agent also changed. A path can
  be known before a query. The agent might also find a different valid fix.
* Compare JUnit names and outcomes against the failing control. How often
  does an agent fix every failure while breaking a previously passing case?
  On projects with a separate passing parent inventory, also check which
  names were added to the suite and how often all of those pass while a
  parent case fails. An assertion can change under an existing name.
  A renamed test counts as an added name. Leave comparisons blank if
  compilation fails or a required inventory is unavailable.

## How many patches verified within a given amount of text?

After completing http4k and starting KotlinPoet, add a descriptive count at
8,000, 16,000 and 32,000 measured tokens per attempt. At each threshold,
count a patch if it verified and its observed exchange was at or below
that size. Keep the full group as the denominator, including short failures
and longer successes. Show the unrestricted result alongside these counts.
Apply the same thresholds to the fresh comparisons, including the
[date and time study](agent-date-plan.md).

Agents received no token ceiling. They could work differently if given one.
The counts describe how much text successful work took in these runs.
They do not predict completion under an enforced budget.

## Follow-up on public feedback

The [public check experiment](agent-feedback-plan.md) varies compilation and
test feedback on one issue selected after grading. It has its own fresh sessions.

## First appearances of files

Added on December 20 after grading eight main issues. This description of
the recorded exchange is exploratory. Keep the original outcomes and tests.
A user reading a correct query result might think it identified a new file.
In the first Sol alias round, the right path was already visible in the
shell. A successful search can also list a path only under text matches.

For every existing file in the reference patch, record the first literal
filename and the first complete repository path up to the first public
check, or submission if no check ran. Search the input before the response
at each operation. A request can supply the path and a shell error can
name a file in the wrong directory. Track text matches separately from
resolved sites. The same file can have both.

Among attempts where the agent edited an existing reference file shown
in a resolved Kast result, count three mutually exclusive categories.

1. **First visible filename.** At least one such result is the first
   recorded appearance of both the name and the path for that file.
2. **Unknown.** No first appearance was established and an omitted reply
   could contain an earlier mention of at least one relevant filename.
3. **Already visible.** Every such filename appeared earlier, including in
   a query input or a previous text match.

An identical filename in a second directory can count as an earlier mention.
The test cannot see what an agent already knew. It cannot determine when
the edit was made, whether the result was read or why a repair succeeded.

## Does asking for help change the comparison?

Added on December 21 after the first ten main issues were graded and
before any of these sessions ran. In the first nine complete issues, the
requested Luna group received 27,323 Kast output tokens. Of these, 14,586
came from help. The requested Sol group received 10,611 Kast output
tokens and none from help. The original request explicitly says
“Run work kast --help for options.” The scoped guide changes several
things at once. To isolate this sentence, run a separate comparison.

Choose the first two KotlinPoet issues in the original task order on
which source-only Sol missed at least once. Use all such issues if
fewer than two qualify. Choose by task number, independent of the
frequency of help requests or any Kast results. This sample is drawn
from the same issues as the [fresh comparison](#fresh-runs-on-the-issues-sol-missed).
Use only new participants, after the main, repeat and alias feedback sessions.

Each selected issue gets three rounds of both runners with the original
compilation check, budgets, task and independent grader. Keep the original
rotation. Prefix run IDs with `g`. Use the following three groups.

* **Source** uses the original source-only instructions.
* **Requested** uses the original Kast request.
* **No help request** uses the same request, deleting only the sentence
  above and its leading space. Help stays available. The instruction to
  make a relevant query stays in both Kast groups.

Compare the two Kast groups within each runner. Report help uptake,
non-help query uptake, verified repairs, help output, the paired geometric
mean change in all measured tokens and total tokens per verified repair.
Keep the full cost of each assignment, including the prompt and failed
work. Also compare each group with fresh source attempts. The descriptive
comparison concerns the effect of the instruction. Subtracting help
tokens after a run cannot show what agents would do without that cue.
