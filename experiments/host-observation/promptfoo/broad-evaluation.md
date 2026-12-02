# Broad evaluation design (draft preregistration)

Earlier suites admitted only cases that the source-only configuration failed.
That rule gives clean effect estimates on hard questions, but it cannot say how often those questions occur or what Kast costs on the rest.
This design samples cases from a defined population, so its estimates describe that population, including the cases where Kast does not help.

Nothing here has run. Sections marked **Decision** need an owner's choice before the case set is frozen.

## Claims under test

1. **Installed effect.** Across the sampled population, an agent with Kast installed the ordinary way answers correctly at least as often as the same agent without Kast, at a measured cost.
2. **Decomposition.** The installed effect equals adoption times the effect when Kast is used. A forced configuration, which puts the skill in the system prompt, measures the second factor.
3. **Stratum effects.** Each stratum reports its own effect, including strata where the expected effect is zero or negative.
4. **Safety.** The rate of complete-but-wrong answers, especially false absence, with and without Kast.

## Population and sampling frames

A case is one request to an agent in a pinned Kotlin or mixed Java/Kotlin Gradle repository.
Three frames supply cases. A seeded script draws every case before any model run.

| Frame | What it samples | Answer oracle |
|---|---|---|
| D: declarations | Uniformly sampled source declarations, stratified by kind, each paired with a question template that applies to its kind | Bytecode call sites (`callsite_oracle.py`), `javap` hierarchy, compiled-model facts that do not come from Kast |
| C: commits | Upstream commits that change Kotlin and their tests; the case reverts the commit and restates its intent as a request | The tests from that commit plus a behavior check written before the run |
| N: no analysis | Requests about docs, build files, strings, comments and test commands in the same repositories | A fixed expected answer or file effect |

Frame D declarations come from a parser that does not use Kast, so declarations Kast cannot see stay in the sample.
Shared names, overloads, operators and calls between Java and Kotlin appear at their natural rate. They are not curated in.

Question templates for frame D: callers of this declaration, every use of this property or class, implementations or overrides, is this unused, and what must change to rename it.

### Weights

Frame weights come from observed requests, not from Kast's strengths.
Local Claude Code sessions since November 2026 issued 1,573 Kotlin-scoped text searches; about 845 searched for an identifier.
A classifier assigns each mined request to a template or to frame N. The resulting shares weight the population estimate.
The mined requests stay local; only the intent counts enter the report.

**Decision:** which transcript sources to mine (Claude Code only, or also Codex), and whether colleagues' anonymous intent counts can be added.

## Repositories

Pinned revisions, each imported once before the run:

| Repository | Why it is in the population |
|---|---|
| `ktfmt` | Small Kotlin library; existing bytecode oracle |
| kotlinx.coroutines | Kotlin multiplatform source sets, `expect`/`actual` |
| Ktor | Kotlin multiplatform server and client modules |
| Spring Framework | Mixed Java and Kotlin, large |
| A Kotlin backend application | Ordinary application code, dependency injection, reflection |
| Kast | Large multi-module Kotlin build the team knows |

An Android application tests a configuration Kast may not support. If it is included, its results form their own stratum. An import failure counts as a Kast failure, not an exclusion.

**Decision:** the backend application, and whether to include Android.

## Configurations

| Configuration | Agent receives |
|---|---|
| Source | Ordinary tools: read, search, edit, and the repository's Gradle build and tests |
| Kast installed | Source tools plus the Kast plugin as `kast agent install` delivers it; the agent must discover the skill |
| Kast forced | Source tools plus the skill text in the system prompt and Kast tools |

The source configuration keeps the build and tests. An earlier corpus baseline was labeled `RESTRICTED` because it lacked them.

Hosts: Claude Code (Sonnet, Opus) through the adoption provider with Kast enabled, and Codex models through the existing Pi provider. Effort is each host's default, not only low.

**Decision:** the model panel and effort levels.

## Measures

- Grounded correctness against the oracle, read format-insensitively.
- Complete-but-wrong answers, and false absence in particular.
- Dollars and tokens, including cache.
- Wall time to the final answer, reported separately for a cold Host and a warm Host.
- Adoption: Kast move rate, first-move rate, and text searches before the first Kast move.

## Analysis

- Pair each case across configurations. Run three repeats per cell.
- Per stratum: exact sign test on discordant pairs within each model. Never pool models.
- Population estimate: stratum effects weighted by the mined shares, with a bootstrap interval over cases.
- Primary comparison: Kast installed against source, Claude Code Sonnet, population-weighted correctness.
- Report every stratum, including null and negative ones.

## Integrity rules

- Freeze the case list, prompts, oracles and their hashes before the first model call.
- Remove a case only for an infrastructure failure, and report each removal.
- When both configurations give the same "wrong" answer on every repeat, audit the oracle before scoring (the d1 jdbc-query lesson).
- Tune adoption wording only on the development split of the adoption suite. Confirm on cases the tuning never saw.
- Pin and record the Kast build, plugin hash, host versions and model identifiers.

## Size and order

1. Pilot: 4 repositories, 15 frame-D cases, 5 frame-C cases and 5 frame-N cases each (100 cases), Source and Kast installed, Sonnet, 3 repeats. About 600 sessions.
2. Read the pilot for oracle defects and adoption failures. Freeze.
3. Full run: all repositories, all configurations, the chosen panel.

**Decision:** budget for the pilot and the full run.
