---
type: Spike
title: "Skill routing"
description: "Read before you split the kast skill, change the session text, or shorten what the skill says about arguments."
resource: "repo://kotlin/apps/control/spikes/skill-routing"
tags: [kast, spike]
timestamp: "2027-01-01T18:00:00Z"
source_revision: f71e2d3bfffe5341620e53aa41d9ae30d48ebe59
code_sources:
  - path: kotlin/apps/control/spikes/skill-routing/arms.toml
  - path: kotlin/apps/control/spikes/skill-routing/cases.py
  - path: kotlin/apps/control/spikes/skill-routing/edits.py
  - path: kotlin/apps/control/spikes/skill-routing/replay
  - path: kotlin/apps/control/spikes/skill-routing/sessions.py
---

# Skill routing

An agent sees the description of the skill and the session text of the hook before it chooses a tool. This spike compares one skill, one skill with five guides, and five skills, each with the shipped session text or a new one.

## What it decides

Issue 1935. Keep one skill. The findings are from 265 read-only Claude Sonnet sessions at medium effort with Kast 0.0.6634, one session for each case and arm. They cost 29.13 USD. 86 edit sessions after them cost 16.26 USD.

- **The session text decides the route.** On 20 Konsist tasks, the shipped plugin loaded its skill 5 times. Five skills with the shipped text loaded one 10 times, and the four reviews gave most of that gain. When the text told the agent to load a skill, each layout loaded one in every task.
- **No arm gave more correct answers.** On 10 KotlinPoet tasks, every arm gave 10 exact lists, also without Kast. They cost 0.79 USD (`none`), 0.58 (`one`), 0.62 (`one-trimmed`), 0.69 (`router-trimmed`) and 0.56 (`split-named`).
- **Shorter guides cost calls.** Kast refused an argument in 4 of 111 sessions with the shipped skill, and in 23 of 136 with the guides. The guides do not list the values of a flag. The replay gives each form.
- **On edits, the shipped plugin is the cheapest arm.** 18 tasks on KotlinPoet, with the rule fixed before the run: 12 migrations of 46 to 195 calls among lookalikes, and 6 tasks that mark each function that can reach a target. The split cost 11% more at the median (p = 0.06 after Holm) and took 48% more time.
- **A deprecation warning misses calls.** Two sessions without Kast found callers that way. Kotlin gives no warning below `@Suppress("DEPRECATION")`, so they missed 1 and 7 calls and reported a complete change. At level `ERROR`, the compiler gave all 18 main-source calls of the second case.

| Edit arm, 18 tasks | Skill loaded | Exact | Median USD | Median seconds |
| --- | ---: | ---: | ---: | ---: |
| `none` | 0 | 16 | 0.225 | 95 |
| `one` (shipped) | 9 | 18 | 0.131 | 53 |
| `one-trimmed` | 18 | 18 | 0.166 | 68 |
| `split-named` | 18 | 18 | 0.164 | 94 |

**Limit of the `Exact` column:** the grader of these runs skipped each overload with the name of the changed function. In 6 of the 16 sampled migrations, two such overloads call that function, so a call left there was not counted. It also did not require that the old function stays. `edits.py` now checks both. The runs were not graded again.

The first grading called one `split-named` list wrong. It names a line of `test-processor`, which the question does not exclude, so the key now permits that line. No KotlinPoet control ran Kast.

## Replay

Prepare the project, then set `SPIKE_PROJECT` to it. The last command must give an answer. The replay starts no model.

```sh
git clone https://github.com/square/kotlinpoet PROJECT && cd PROJECT
git checkout 0f21f81084abc86c406e915137b070936e2e7516
f=kotlinpoet/src/jvmMain/kotlin/com/squareup/kotlinpoet/CodeBlock.kt
sed -i.old 's/^  public fun isEmpty(): Boolean = formatParts.isEmpty()/  public fun isEmpty(): Boolean = formatParts.all { it.isBlank() }/; s/keepBalanced: Boolean = false/keepBalanced: Boolean = true/' $f
rm $f.old; git commit -am 'Treat blank parts as empty'; kast find CodeWriter
```

`sessions.py` starts the paid sessions of the table, for about 4 USD. `edits.py` runs the migrations. The first lines of each name the steps. The code of the reach tasks is not here. The grades also need the compiled main classes of `kotlinpoet`, `interop/ksp` and `interop/kotlin-metadata`.

## Continue when

Another model or host loads the skill too seldom and then gives wrong answers. Sonnet loaded it for each reach task without a new session text.
