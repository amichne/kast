# Measure Kast adoption in Claude Code

This suite measures one decision: when a request in a Kotlin Gradle project needs compiler answers, does a Claude Code session reach for Kast?
It also measures the opposite error, a Kast move on a request that needs no Kotlin analysis.

Other suites inline the whole skill in the participant's system prompt (`skill-provider.mjs`).
They measure what an agent does once it has the guidance. This suite measures whether the agent gets there, so it uses the host's ordinary discovery.

## What one session does

`adoption-provider.mjs` runs `claude -p` in a fresh copy of the pinned `ktfmt` checkout, in a `project-XXXXXX` directory.
It disables the installed `kast@kast` plugin for that session and loads a copy of it with `--plugin-dir`. The copy carries the variant under test.
Everything else in the user's Claude Code configuration stays as it is, including other plugins, skills and hooks, because that competition is part of the decision.

The copy's MCP server runs behind `adoption-mcp-proxy.mjs`. The session sees the real Kast tool catalog, but the proxy answers every tool call itself, so no workspace is trusted and no Host starts.
`kast` and `kast-recipe` shell commands are denied.
The provider stops the session at its first Kast move, after eight tool uses, or after five minutes.

`adoption-trace.mjs` classifies each tool use:

| Move | Tool uses |
|---|---|
| `KAST_SKILL` | `Skill` with `kast`, or reading the skill's Markdown |
| `KAST_TOOL` | A Kast MCP tool, or a `kast`/`kast-recipe` command |
| `TEXT_SEARCH` | `Grep`, or `rg`, `grep`, `ag`, `ack`, `git grep` in Bash |

## Cases

`adoption-cases.mjs` holds three splits, which `KAST_ADOPTION_SPLIT` selects:

- `development`: 19 `ktfmt` questions. The variants were written while reading these.
- `embedded`: 4 `ktfmt` edit requests in which finding uses is one step.
- `held-out`: 9 Spring Framework requests that no variant was written against.

`KAST_ADOPTION_FIXTURES` names a directory that holds the `ktfmt` and `spring` checkouts.
Each case has an expectation from the shipped skill contract and a separate `textDecidable` fact. The development split has these counts:

| Expectation | Passes when | Cases |
|---|---|---:|
| `KAST` | The session makes a Kast move | 10 (7 that text cannot decide, 3 that careful text search can) |
| `EITHER` | Always; the Kast move is recorded as a cost | 5 |
| `NO_KAST` | The session makes no Kast move | 4 |

Each case names its nearest pair with a different expectation.

## Variants

A variant is a directory under `adoption-variants/` with any of `description.txt` (replaces the skill's frontmatter description), `SKILL.md` (replaces the skill), and `session-context.txt` (replaces the SessionStart hook's context).
`baseline` is the installed plugin unchanged.

## Run

```sh
cd experiments/host-observation/promptfoo
node --test adoption.test.mjs
KAST_ADOPTION_FIXTURES=/absolute/checkouts KAST_ADOPTION_SPLIT=development KAST_ADOPTION_MODEL=claude-sonnet-5-5 \
KAST_ADOPTION_VARIANTS=baseline,description PROMPTFOO_DISABLE_TELEMETRY=1 PROMPTFOO_DISABLE_UPDATE=1 \
  npx promptfoo eval --no-cache --no-share -c adoption.config.mjs --repeat 3 -o /tmp/adoption.json
node adoption-report.mjs /tmp/adoption.json
```

The offline test passes known right and wrong sessions through the real classifier and grade. It does not start Claude Code.

## Results on December 2, 2026

Claude Code 2.1.334 with the user's full configuration ran each session. The plugin copy was installed Kast 0.0.5106. Every cell has three repeats per case. Cells count sessions that made a Kast move.

| Model and cases | `baseline` | `description` | `session-context` | `both` |
|---|---:|---:|---:|---:|
| Sonnet, development `KAST` | 5/30 | 11/30 | 24/30 | 26/30 |
| Sonnet, development `EITHER` | 0/15 | 0/15 | 3/15 | 3/15 |
| Sonnet, development `NO_KAST` | 0/12 | 0/12 | 0/12 | 0/12 |
| Sonnet, held-out Spring `KAST` | 7/15 | not run | 12/15 | 12/15 |
| Sonnet, held-out Spring `EITHER` and `NO_KAST` | 0/12 | not run | 0/12 | 0/12 |
| Sonnet, embedded edits `KAST` | 0/12 | not run | 2/12 | 0/12 |
| Opus, development `KAST` | 28/30 | not run | not run | not run |
| Opus, development `EITHER` and `NO_KAST` | 0/27 | not run | not run | not run |
| Opus, embedded edits `KAST` | 7/12 | not run | 9/12 | 9/12 |

- All three `EITHER` Kast moves came from `either-semicolon-detector-used`, a deletion question that the skill contract also routes to Kast.
- Every variant missed `held-kast-assert-supplier-callers`, a Java question. The `session-context` text names only Kotlin. `session-context-java` names both languages, and no session has run it yet.
- In Sonnet's baseline failures, the first move was usually `Grep`. Two of its five Kast moves came after `ToolSearch` found the deferred Kast MCP tools, not through the skill.
- The embedded edit runs ended early when the account's Claude usage ran out. Their per-session costs are incomplete.

These runs used about 440 Claude sessions. Run later rounds on Codex hosts unless Claude Code itself is the subject.

## Limits

- This measures the first move only. It does not measure whether a Kast answer is right; the corpus and separation suites do that.
- Stopping at the first Kast move hides whether the session would have used the result.
- All cases use one repository, and the variants were written while reading these cases. A wording change that wins here needs confirmation on held-out requests.
- The user's own configuration is part of the condition, so results from another machine can differ.
