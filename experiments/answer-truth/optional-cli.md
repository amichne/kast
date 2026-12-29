# Will an agent choose Kast for a CI review?

The [two KotlinPoet comparisons](ci-routes-results.md) measured a
workflow in which a CI job ran five queries and gave their output to an
agent. They cannot tell us whether agents would discover the command,
choose the right depth or understand its output on their own.

## Plan written before the first optional session

Use the [admitted set](ci-routes.md#fixed-workload) unchanged. Give both
arms exactly the original source task and its source tools. Keep the
compiler and build cache outside these shells. The [compiler-access
check](compiler-access.md) has a different baseline.

In the Kast arm offer the read-only navigation commands in the prepared
project, with this branch's skill and its references. Start with no
reports. Give no task-specific suggestion to use the tool or a particular
command. Keep non-use, partial results, mistakes and rejected queries in
the comparison. Count help and failed attempts separately from answered
semantic queries. Call a session a user of Kast only if it receives at
least one complete or partial navigation answer.

1. Check access, isolation, timing and grading with throwaway fixtures.
   Then run one fresh timing pair on set 01, source first. Inspect query
   delivery and record problems. Discard the tracer. Do not change
   guidance or select cases based on the tracer's grades.
2. Run all 18 pairs from scratch, one Sol 6.2 low session at a time.
   Launch source first on odd sets and Kast first on even sets.
   Restart the project and record the wait. Use the same 25-minute
   clock in both arms. All CLI time falls inside that clock. Do not add
   it to the total again. Record the release, branch skill and eligibility
   for every session.
3. Keep the [scoring and paired analysis](ci-routes.md#admission-and-comparison).
   Compare by assignment. Count exact plans, correct test lists and
   usable work. Report overall time and time per exact plan including
   all attempts and one workspace wait, plus the case of a wait per plan.
   Inspect results outside the original screen separately. Show query
   counts and time to explain the result. They do not measure model cost.

This is a delivery check on familiar cases. Analyze it on its own. Do
not add it to the first two passes as evidence from new projects or use
differences between passes as estimates of the skill's effect.

## How to reproduce the comparison

Use Python 3.12 and the [same KotlinPoet workspace, pinned graph,
Promptfoo and shell procedure](ci-routes.md#reproduce-the-grader).
Prepare `choice-01` through `choice-18`. The script checks that the
installer and fetched main revision agree. The original
[source screen](ci-routes.md#admission-and-comparison) admits this
family. The source task bytes are identical.

For the optional arm, the [task](ci_routes.py) appends the same
[skill text](cases/choice-skill.txt) in every case. Use the
[skill directory at b45942246](https://github.com/amichne/kast/tree/b459422467970e4f76415a62e151ed6ddc717fde/agent-tools/skills/kast).
The private shell mounts the three Markdown files read-only.
Preparation and collection check their contents against the frozen
text and reference hashes. The assignment fingerprint includes the
references and a separate case ID so the replay provider will reject
a submission from a workflow with supplied reports.

The [client](navigation_client.py) in the optional shell forwards
navigation requests through a local socket. The [runner](optional_cli.py)
accepts only `find`, `callers`, `callees`, `uses`, `implementations`,
`walk` and help or version requests. It runs the installed tool outside
the shell, on the fixed checkout. Source file paths must stay under
`src`. A scope can also be the project root. Commands within a shell
invocation run serially. The shell sees neither the installation nor
host settings. It has no external network. The source arm has no client,
skill or socket. This measures optional navigation under those limits.

Inspect `navigation` in a submission receipt for each request's arguments,
exit, clock and output digest. The runner checks that every request
falls inside a timed shell command. Count non-help, admitted queries
exiting 0 or 10 as answers. A partial answer may have no usable records.
The `navigation_ms` column in the per-set results sums invocation times
inside the clock. `query_ms` and `complete_reports` concern pre-generated
reports and must both be zero. A non-user contributes to all measures of
work and quality.

### Check the grader first

```sh
python3 impact_session.py --routes controls --choice --out "$RUN/choice-controls.tsv"
ROUTE_SUBMISSIONS="$RUN/choice-controls.tsv" promptfoo eval \
  -c promptfooconfig-choice.yaml --no-share --no-cache --no-write --max-concurrency 1 \
  --filter-pattern '^choice-(01|14|17|04|06|08) '
```

On 29 December 2026 Promptfoo 0.127.0 accepted the six valid plans,
rejected the six seeded errors and reported zero evaluator errors
(exit 100). These are controls only.

### Check real navigation before timing an agent

A first throwaway shell could read help and the version, then received
`CONFIGURATION_CONFLICT`. The runner had left out
`KAST_GRADLE_IMPORT_VARIABLES`, which named `GRADLE_RO_DEP_CACHE`
when we prepared the project. We added a regression test and kept
that setting with the other host settings outside the private shell.
No participant had opened a task.

In a second throwaway pair the source shell had no Kast command or
skill directory. The optional shell read the skill, checked help and
version and requested a depth-four caller walk for `FunSpec.builder`
at line 587. It received 289 records with a normalized digest matching
`routes-01/F01` in both earlier comparisons. A request to change the
workspace was denied. The invocation receipts recorded two help or
version requests, one complete answer and one denial. The digest of
the bytes inside the shell matched the runner's output digest. Neither
throwaway pair enters the comparison.

## Timing tracer

On 29 December 2026 two fresh Sol 6.2 low sessions ran set 01
sequentially, source first. Both delivered all 763 shortest paths.
The source session used 36 shell commands in 414.776 seconds. The
optional session used 30 in 320.162 seconds. Even after charging the
14.765 second workspace wait once, this pair took 19.25% less time
with Kast. Promptfoo 0.127.0 accepted both [sealed submissions](choice-tracer.tsv)
with zero evaluator errors. See the [timings](choice-tracer-cases.tsv).

The optional session made two help requests and 180 semantic requests
(171 walks, eight uses, one callers). Of those, 174 returned complete
and six partial answers. The agent scripted 159 depth-one walks from
references. Across all requests the invocations summed to 151.216
seconds. Some shell commands overlapped, so at least one request was
in flight for 150.451 seconds. Both measures are inside the clock.

This pair established that an agent can choose and script the CLI.
It does not enter the 18-pair comparison below. No instructions or
grading rules changed after the tracer.
