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

Issue 1935. Keep one skill. The findings are from 265 Claude Sonnet sessions at medium effort with Kast 0.0.6634, one session for each case and arm. They cost 29.13 USD.

- **The session text decides the route.** On 20 Konsist tasks, the shipped plugin loaded its skill 5 times. Five skills with the shipped text loaded one 10 times, and the four reviews gave most of that gain. When the text told the agent to load a skill, each layout loaded one in every task.
- **No arm gave more correct answers.** On 10 KotlinPoet tasks, every arm gave 10 exact lists, also without Kast.
- **Shorter guides cost calls.** Kast refused an argument in 4 of 111 sessions with the shipped skill, and in 23 of 136 with the guides. The guides do not list the values of a flag. The replay gives each form.
- **Migrations do not separate the arms.** `edits.py` asks for a new function beside an old one and for each call of the old one to move. In a screen with 48 to 258 calls among more calls with the same name, agents got 4 of 4 exact with the shipped plugin and 4 of 4 without Kast. The compiler guides both.

| KotlinPoet arm | Skill loaded | Direct command | Exact | USD |
| --- | ---: | ---: | ---: | ---: |
| `none` | 0 | 0 | 10 | 0.79 |
| `one` (shipped) | 1 | 3 | 10 | 0.58 |
| `one-trimmed` | 10 | 7 | 10 | 0.62 |
| `router-trimmed` | 10 | 9 | 10 | 0.69 |
| `split-named` | 10 | 10 | 10 | 0.56 |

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

`sessions.py` starts the paid sessions of the table, for about 4 USD. Its first lines name the three steps. The grades also need the compiled main classes of `kotlinpoet`, `interop/ksp` and `interop/kotlin-metadata`.

## Continue when

A set of tasks exists that agents solve only part of the time. Then compare `one`, `one-trimmed` and `split-named` on correct results, with real edits that must compile.
