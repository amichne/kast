---
name: kast-eval
description: Dispatch and monitor a Kast evaluation in the private findings repository. Use when asked to run a remote smoke check, declaration suite or paired answer-truth pilot, choose a model, reasoning effort or Kast build, or collect the results of a dispatched evaluation.
---

# Run Kast evaluations

Run from a Kast checkout with GitHub CLI access to the private findings repository.
Keep provider setup, credentials, environment selection and case definitions in that repository.

1. Check the current contract with `gh workflow view codex-cloud-probe.yml -R amichne/kast-findings --yaml`.
   Use its supported providers and suites. For a request to check an existing run, skip dispatch.
2. Use the requested provider, model, reasoning effort, suite, Kast version or commit, and upload choice.
   Defaults are `codex`, `gpt-6.2-sol`, `default`, `smoke`, `main` and `true`.
   Use a reasoning level listed in the workflow. With `default`, the model keeps its own setting.
   For this checkout use `git rev-parse HEAD` and verify the commit is pushed. Uncommitted edits cannot run remotely.
   Upload saves private result artifacts. It does not publish dashboard records.
   For `answer-truth`, choose one to four paired case IDs from the workflow's pinned harness.
   Pass them as a comma-separated `cases` value. Blank selects the two Konsist API questions.
   Each question starts separate source and Kast threads. Tool restrictions rely on instructions.
   Treat this as an accuracy pilot. A dashboard request requires upload and a reviewed submission.
3. Dispatch once. Pass values as quoted arguments, never as shell code.

```bash
gh workflow run codex-cloud-probe.yml -R amichne/kast-findings --ref main \
  -f "provider=${provider:-codex}" -f "model=${model:-gpt-6.2-sol}" \
  -f "cases=${cases:-}" -f "reasoning=${reasoning:-default}" -f "suite=${suite:-smoke}" -f "kast=${kast_ref:-main}" -f "upload=${upload:-true}"
```

4. Use the returned run URL. If absent, use `gh run list -R amichne/kast-findings -w codex-cloud-probe.yml --event workflow_dispatch --limit 10 --json databaseId,displayTitle,createdAt,url` and match the dispatch time and inputs. Resolve ambiguity before attributing a run. Never retry an uncertain submission automatically.
5. Watch with `gh run watch "$run_id" -R amichne/kast-findings --exit-status`. Check the collector for every case, even on failure. When upload is enabled, download with `gh run download "$run_id" -R amichne/kast-findings --dir "$(mktemp -d)"` and inspect each result.json. Otherwise use the job summaries and logs.
6. For `answer-truth`, report the verdict, missing count and extra count for each arm.
   A graded answer can be wrong. Count only `TRUSTED` as a pass. Compare matched pairs only.
   When asked to publish, follow [the pilot submission steps](publication.md).
7. Report the run link, provider, requested model and reasoning effort, suite, resolved revision, observed Kast version and per-case outcomes. Check that every case has a distinct launch thread and a matching collector result. Separate setup or collection failures from incorrect answers. Keep smoke checks separate from benchmark data. Never copy credentials, raw replies or logs into the public repository.
