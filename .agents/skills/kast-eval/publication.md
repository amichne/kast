# Publish an answer-truth pilot

Use a clean checkout of `amichne/kast-findings` on main. Read its AGENTS.md.
Public dashboard records include question IDs, grades, model, revisions and notes.
Keep downloaded artifacts in a fresh external directory.

1. Match the workflow run ID and attempt to the selected artifacts. Verify each thread against launch logs.
   Check the expected case IDs against the dispatch and the runner's defaults when cases were blank.
   Use the pinned harness commit from the workflow in a clean Kast checkout.
2. Set `run` to a fresh lowercase ID and `build` to the resolved full Kast SHA.
   Supply exact case IDs even for the default subset. Use the actual version, model and reasoning level.
   From the findings checkout, create a local draft.

```bash
pilot=(python3 scripts/record_run.py "$run" --harness "$harness" --cloud-results "$artifacts"
       --workflow-run "$run_id" --cases "$cases" --version "$version" --build "$build"
       --model "$model" --reasoning "$reasoning")
"${pilot[@]}"
```

3. Review `runs/$run/run.json` for public release. Check that every planned pair is complete.
   Submit with `"${pilot[@]}" --submit` only when authorized. The importer recreates the record
   from the same inputs in a temporary checkout.
4. Monitor the dashboard workflow for the submission commit. Confirm the public page contains
   the run ID and matching grades, then link to `https://amichne.github.io/kast-findings/#RUN_ID`.
