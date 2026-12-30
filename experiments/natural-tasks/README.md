# Natural-task evaluation

This study asks whether a coding agent with Kast installed the ordinary way uses fewer tokens on real repair tasks.
The tasks run in full Java and Kotlin repositories, and the agent must not finish fewer of them.
The [evaluation corpus](../answer-truth/corpus.md) states the screen that a task must pass before a confirmation run.

Only the verification ladder and the development smoke have run, and their episodes are development evidence, never analysis data.
On December 2, 2026 the ladder ran 10 episodes on two tasks from an open-source GPS tracking server.
Six tasks then passed qualification, and the smoke ran each once per arm on one model.
No smoke episode ran a Kast query, so the smoke says nothing about Kast's effect.
The protocol records both runs under `observed_verification`.
The two ladder tasks keep their [hidden probes](hidden-probes/traccar) in this directory.
The primary claim covers Gradle workspaces only, because Kast supports only Gradle workspaces.

## Design

[`protocol.json`](protocol.json) is the preregistration draft. In short:

- **Unit.** One historical issue and its repair, at the fix's real parent commit, in the full upstream repository with ordinary tools.
- **Harness.** Every episode runs in the Pi coding agent, served by the owner's Codex subscription through Pi's `openai-codex` provider. Reports name the harness, the Pi version and the provider.
- **Arms.** Source tools only, against source tools plus Kast as `kast agent install` delivers it to Pi. Kast use stays optional. Each episode gets its own home directory and Pi agent directory. A trace check invalidates any source-arm episode that saw Kast.
- **Models.** `openai-codex/gpt-6.1-terra` and `openai-codex/gpt-6.2-sol`, both at thinking level low, analysed separately and never pooled.
- **Primary measure.** Total billed tokens per task, as the task-level mean log ratio, Kast against source. Holm across the two models.
- **Guardrail.** Verified completion must be non-inferior within a 15-point margin, or no token claim stands.
- **Repeats.** Three runs per arm, averaged within each task. Runs are never counted as separate tasks.
- **Sample size.** A required 24-task pilot measures the variance components. [`cluster_plan.py`](cluster_plan.py) turns them into the confirmation size. A bootstrap over pilot tasks checks that size before it is frozen.
- **Navigation stratum.** Tasks whose reference fix changes a declaration that compiled code in another file references. The tag comes from [`callsite_oracle.py`](callsite_oracle.py) or `javap` on the base build, never from Kast. It is reported as a secondary result, not a quota.

[`candidates.json`](candidates.json) holds eight development cases and three stress cases, each with its oracle design, nearest wrong repairs and qualification risks.
They were chosen by mechanism, so they qualify the harness and never count toward confirmation.

[`power-scenarios.json`](power-scenarios.json) is exact single-run McNemar power for nine planning scenarios, reproduced by [`mcnemar_power.py`](mcnemar_power.py).
It now serves only the completion-superiority secondary analysis.

## Decisions

The owner settled these on December 2, 2026:

- The non-inferiority margin for completion is 0.15. With the illustrative variances, confirmation needs about 56 tasks at three runs per arm.
- The smallest token reduction worth detecting is 20%, a ratio of 0.80.
- The episode budget is set after the pilot.

## Order of runs

Small verification runs come first, and each must pass before the next starts:

1. One task in both arms on Terra: two episodes that prove the harness, the subscription credential, arm isolation and token receipts.
2. Two tasks in both arms on both models: eight episodes.
3. The 16-episode development smoke on Terra.
4. The 24-task pilot, then the frozen confirmation run.

The first two steps are harness evidence only and never enter an analysis.

## Run a campaign

Earlier campaigns lost hours to slow, opaque runs. Follow these rules for every screening, qualification, or episode run:

- **Cheapest rejection first.** Before a clone or a build, reject what a text check can reject, such as a `git grep` count of a pivot's references outside its file. A candidate that fails a cheap check never pays for a Gradle build.
- **Smallest run first.** Start with one candidate or one episode, then widen. Put the slowest builds last, never in a small first batch.
- **Estimate, then hold to it.** State the expected duration before you start. When a step runs past twice that, stop it and report why; do not wait silently or restart.
- **Fix in place.** A restart repeats every finished screen and build. Before you restart, record what the restart repeats and why a fix in place is not possible.
- **Try unreleased work locally.** Install the commit as a local product (see the root `AGENTS.md`), instead of waiting for `main` CI or a release.
- **Report without being asked.** Keep a progress log with the newest entry first. Update it when each batch finishes, and report the update.
- **Report in plain language with sources.** Give each result as a count with its source file, for example "Luna used Kast on 3 of 5 requests (p = 0.125), from `sign-tests.md`". Say what has not been measured yet. Never call an effect significant without its test.

## Runner

[`episode_runner.py`](episode_runner.py) plans a campaign, runs one Pi episode, grades one patch and summarizes the records.
It names no machine. Tools come from `PATH`, and the Java home, credential and directories come from arguments. A missing one stops the command with a typed failure.

- An episode checks out the base commit alone, with no remote, so the fix commit is not on disk.
- By default Pi uses the subscription-backed `openai-codex` provider. An episode receives only its own access credential.
  The runner removes the token file when Pi exits.
- The grader receives only the patch. It excludes the participant's test edits and installs the hidden tests on a clean base checkout.

A private repository holds the hidden tests and the qualification receipts. Its GitHub Actions workflow runs each
episode and each grade on a separate fresh Linux VM. Provider secrets belong in the execution environment.

### Admission and records

The command-line planner keeps the 256-job GitHub Actions limit. A caller that partitions the plan before submitting
matrices can call `plan(..., matrix_limit=None)` and preserve the adjacent pairs in the returned order.

Use `project_provider(document, provider, now_seconds, timeout_seconds)` before building or admitting work. A Codex
credential must be a Pi OAuth document with at least two hours remaining and enough time for the participant budget.
The runner checks again after preparation, just before starting Pi. A refresh token is never copied into the episode.
Give `episode --credential` a private file and use `--consume-credential` to remove that file on read.

For a separate, opt-in comparison, `--provider anthropic` takes a raw Anthropic API key file and uses API billing.
Keep these observations separate from the registered study. Give both arms the same Pi version, exact model ID,
thinking level, prompt, tools and timeout. The runner checks every assistant message against the selected provider
and exact model, including any concrete `responseModel` the provider reports. Campaign exports require the effective
thinking level in the journal or events (`thinking_source` must be `trace`). A command argument alone is insufficient.
Each assistant turn needs a nonzero token receipt. Reported reasoning tokens are part of the output count.
The last assistant message must finish with `stop` and Pi must emit `agent_settled` without an abort.
A source-arm leak invalidates the episode. A provider quota error sets `quota_exhausted` so the caller can pause admission.

For campaign episodes (`--export`), Pi 1.7.0 uses server-sent events and disables agent retries, provider retries,
cache warming and automatic compaction. This avoids a second paid request after a transport failure or a truncated
response. `--offline` disables startup catalog refreshes while allowing the requested model call. `--no-approve`
ignores project-local Pi configuration. Repository `AGENTS.md` and `CLAUDE.md` still load, and both arms keep Pi's
default tools.

Use separate directories for `--record` and `--export`. Keep the raw record on the disposable worker. For an episode,
the export contains only `episode.json` and `patch.diff`. Grade only a record with a null `failure_reason`. For a grade,
the export contains only `grade.json`, with counts and the patch digest. Verify the digest against the episode before
accepting the grade. Keep raw traces, logs and hidden test names out of uploads. Run untrusted code in a separate
account without access to workflow credentials, refresh tokens, or workflow command files. Treat even the exported
patch as untrusted input.

## Checks

The `naturalTaskTest` Gradle task runs the unit tests in this directory with the repository's pinned Python test environment:

```sh
mise run gradle naturalTaskTest
```

The tests cover four things:

- The oracle against a compiled Kotlin sample with call sites derived by hand from its source.
- The planning helper against hand-computed task counts.
- The power table against an independent log-space recomputation.
- The episode runner against local Git repositories, a stand-in Pi and a real grade command. They check the checkout, the credential, the patch, the grade and the trace summary.

The oracle reads `javap -c -l -p -s` output and source lines. The answer-truth inventory also gives it each
class's Kotlin source map, read from the class file. The command below does not:

```sh
python3 callsite_oracle.py sites CHECKOUT CLASSES SOURCE_ROOT MODULE DECLARATIONS.json
```

[The compiled sample](oracle-sample/README.md) pins each oracle rule with its real `javap` output.
