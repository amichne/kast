# Check what a local agent actually consumes

This is a separate instrumentation check. Fresh Sol sessions expose the
elapsed time of shell work here, but no provider token receipts. A local
model can report its own token counts. Its usage cannot stand in for Sol,
and its tokens have no API charge. [Recorded Claude sessions](productivity.md)
are the source of the dollar comparison.

## Plan

Use one fresh pair on the small [CI matrix](test-impact.md) timing case
`impact-ParameterizedTypeName-1`. This is a tracer, excluded from the
source screen and any estimate of the effect on Sol. Give the local model
the identical participant inputs through the isolated shell. Use one server
slot, greedy generation, one session at a time, source first. Clear the
prompt cache at each session start and allow cache reuse within that
session. The deadline is 25 minutes per session. Retain incorrect answers.
Compare total usage only for complete receipts and report how much of the
requested work each answer got right.

The [driver](local_trial.py) sends the task, conversation and tool schemas
only to a loopback endpoint. The model can use the same private Bash shell
and a submit tool. The driver stores each response's usage without storing
the conversation. Sum prompt and completion tokens over all model turns.
Cached prompt tokens are a subset of the input. Uncached input plus output
is a separate figure. Reject missing usage or any cache hit on turn one.
An interrupted request can leave a partial ledger. Never use that prefix
as a complete session price.

## Reproduce

Use llama.cpp build 13801, commit `2342220a6` on Linux x86-64. The model is
[Qwen3.5-4B, Q4_K_M](https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/tree/e87f176479d0855a907a41277aca2f8ee7a09523).
For the GGUF check SHA-256
`00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4`.
With `MODEL` set to the path, start the CPU server in a separate terminal.

```sh
llama-server --host 127.0.0.1 --port 18765 --no-webui --no-slots \
  -ngl 0 -m "$MODEL" --alias qwen35-4b-q4km --ctx-size 65536 \
  --parallel 1 --threads 3 --threads-batch 3 --reasoning off --jinja \
  --no-context-shift -cram 0 --no-warmup
```

[Prepare the workspace](test-impact.md#reproduce-the-matrix-check), install
the latest main and use a new `RUN/local` directory. Measure workspace setup
separately. For each arm prepare a fresh shell and call the driver exactly
once. Inspect the exit status and `usage.tsv` before running the next arm.

```sh
case_id=impact-ParameterizedTypeName-1
for arm in source kast
do
  python3 impact_session.py prepare --run "$RUN/local" --case "$case_id" \
    --arm "$arm" --model qwen35-4b-q4km
  python3 local_trial.py "$RUN/local/$case_id/$arm"
done
python3 impact_session.py collect --run "$RUN/local" --out "$RUN/local.tsv"
python3 impact_report.py "$RUN/local.tsv" --phase tracer
```

## Result on 29 December 2026

**Both sessions expired.** After reading the task and a short table, each
local agent requested output the size of the entire 75,568-byte test inventory.
Neither finished processing that request within 25 minutes. The two complete
model turns per arm in the [usage log](local-tracer-usage.tsv) omit the final,
interrupted request. A zero in the first cached column confirms that the
sessions started independently. The prefixes cannot establish a token ratio
or a price.

The [timing ledger](local-tracer.tsv) charges 1,500 seconds in each arm and
6.133 seconds for five complete Kast queries. Each arm earned zero of 113
required test pairs. The CPU server ran at low priority on a shared machine
and restarted between arms. The small quantized model and this machine's
throughput limit what the check can show. Keep local inference off during the
main Sol comparison.

The pilot used main `c800d9fabdf1c1fead152731b0f101742313529b`, Kast
`0.0.6297` and the KotlinPoet revision in the ledger. Promptfoo 0.127.0
graded both timeouts as failures with no provider errors.

```sh
python3 impact_report.py local-tracer.tsv --phase tracer
IMPACT_SUBMISSIONS="$PWD/local-tracer.tsv" promptfoo eval \
  -c promptfooconfig-impact.yaml --no-share --no-cache --no-write --max-concurrency 1 \
  --filter-pattern '^impact-ParameterizedTypeName-1 '
```
