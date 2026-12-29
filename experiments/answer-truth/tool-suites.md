# Tool suites: what each new command changes for an agent

Five Promptfoo suites ask if the newest Kast commands let an agent give an answer that it can trust, or give it for less money.
Each suite covers one command. A case asks for one complete set, so a list with one line too few is wrong.

| Suite | Command | Question | Cases | Lines in an answer |
| --- | --- | --- | ---: | ---: |
| `untested-functions` | The anti join of `kast query`, or `kast uses` for each function | Which functions of a package does no test call? | 9 | 11 to 137 |
| `type-facts` | `kast query --return-type` | Which functions return each of these types, also when the source does not write the type? | 6 | 87 to 257 |
| `rule-baseline` | `kast rule check --baseline` | Where do four rules, their baselines and the code no longer agree? | 5 | 29 to 34 |
| `library-uses` | `kast query --library` | Where does the code call each of these overloads of a library function? | 6 | 46 to 146 |
| `call-replacement` | `kast edit plan-call-replacement` | Which calls can one rule change, and which uses must stay? | 6 | 26 |

A text search cannot answer most of these questions directly. The text of a call does not show an inferred type, an overload or
the class that owns a member.

## Arms

| Arm | What the agent has |
| --- | --- |
| `source` | Search, read and shell tools. Kast is not reachable. |
| `kast` | The same, with Kast and its installed skill. The agent decides if it uses Kast. |
| `guided` | The same as `kast`, and one line that names the section of the skill for the task. |

The difference between `source` and `kast` is the effect of an installation. The difference between `kast` and `guided` is the cost of
finding the command. A command that helps only in `guided` needs a better place in the skill.

The prompt tells each arm not to build the project, not to run a compiler and not to download anything. It permits scripts.
There is no limit on output. Each session runs in its own mount namespace, where the answers, this repository, other sessions and the class
files of the checkout are absent.

## Grades

An answer holds its lists and the word of the agent on whether they are complete.

| Grade | Meaning |
| --- | --- |
| Trusted | Exact, and called complete |
| Cautious | Exact, but not called complete, so someone must check it |
| Warned | Wrong, and not called complete |
| Misleading | Wrong, but called complete |

## Answer keys

No expected line comes from Kast.

| Suite | Source of the key |
| --- | --- |
| `untested-functions`, `rule-baseline` | [One compile that marks every function](batch_oracle.py); the warnings name each use |
| `type-facts` | The descriptor of each compiled method, and the written type of a member without code |
| `library-uses` | The calls in the bytecode, placed by the line tables |
| `call-replacement` | The forms of [a generated project](replacement_workspace.py), which its `verify` command checks with the compiler |

Kast has one part in the inputs. It prints the unchanged baselines, because a baseline names functions by declaration keys. The freeze
stops if the compiler does not confirm each entry, and then changes the baselines itself.

`tool_suites_freeze.py freeze` gives the same [cases](cases/tool-suites.json) byte for byte when it runs again.

## Comparison: the plan

Written on 29 December 2026, before the first counted session. The skill changed after [the screen](#screen-on-sonnet-29-december-2026): it now names
each command. The comparison thus also shows if that is enough.

- **Sessions:** all 20 cases of `type-facts`, `untested-functions` and `rule-baseline`, once in each of the three arms, on Sonnet at low effort.
- **First measure:** the cost of a session with `kast` divided by the cost with `source` on the same case. The report gives the ratio of the totals for
  each suite, the number of cases that cost less, and an exact two-sided sign test over the 20 cases.
- **Second measure:** trusted answers, by an exact two-sided McNemar test over the 20 cases.
- **`guided` against `kast`:** what it still costs to find the command. No claim about Kast uses it.
- **Rules:** a session that reaches the time limit counts as not trusted, with its cost unknown. A session that the harness broke runs again. No other session
  runs again, and each result is in the report.

## Screen on Sonnet, 29 December 2026

This is a screen: one session for each arm on 13 of the 32 cases, at low effort. It decides which suites to run. It is no result to quote,
and [a comparison needs fresh sessions](corpus.md#admit-a-task). Kast 0.0.6291, main `383b4a33fff0186a2acaa1cc7e6c84be993f1ff8`.

| Suite | Cases | Trusted: `source` | `kast` | `guided` | Cost: `source` | `kast` | `guided` |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `type-facts` | 3 | 1 | 1 | **3** | $2.24 | $1.95 | **$1.64** |
| `untested-functions` | 4 | 2 | **4** | **4** | $2.12 | **$1.13** | $1.26 |
| `rule-baseline` | 2 | 2 | 2 | 2 | $1.63 | $0.69 | **$0.35** |
| `library-uses` | 2 | 2 | 2 | 2 | $1.01 | $0.89 | **$0.69** |
| `call-replacement` | 2 | 2 | 1 | 2 | $0.29 | $0.28 | $0.32 |
| **All** | **13** | **9** | **10** | **13** | **$7.29** | **$4.94** | **$4.26** |

Each of the 13 `guided` answers was exact and called complete.

### Which suites to run

| Suite | Decision | Reason |
| --- | --- | --- |
| `type-facts` | Run for correctness and cost | `source` called 2 of 3 wrong lists complete. At that rate the paired test needs 9 cases, and the suite has 6. |
| `untested-functions` | Run for cost first | `source` was exact on 3 of 4, and sure of 2. Cost fell on 4 of 4 cases with `kast`, and on 3 of 4 with `guided`. At that rate a gain in exact lists needs 24 cases, and the suite has 9. |
| `rule-baseline` | Run for cost | `source` was exact each time, and paid 2.4 to 4.6 times as much. |
| `library-uses` | Run for cost, at low priority | `source` was exact on 5 of 5 cases. |
| `call-replacement` | Do not run | `source` was exact on 6 of 6 cases at $0.15 each. The agent reads the generated files whole, so there is nothing to improve. |

### Kast cost less but took longer

The 13 sessions took 22 minutes with `source`, 39 with `kast` and 62 with `guided`. Sessions ran beside each other on 4 processors and shared one
Host, so these times are only an upper bound. Measure time with one session at a time. In `type-facts`, most of it is in Kast
queries over all of `core` or `connect`.

### What stops the agent

1. **The skill does not name the new commands.** `SKILL.md` has no word on `--return-type`, `--library`, `rule check` or
   `plan-call-replacement`. They are in `recipes.md` and `public-cli.md` only. In two `type-facts` cases, the `kast` agent
   did not use `--return-type`, and gave a wrong list that it called complete. With one line that names the section, it was exact.
2. **`--return-type` over `core` is partial.** Four modules cause it: `core/incubator`, `core/server/shutdown-integration-test`,
   `core/template/jte` and `core/template/pug4j`. They compile without an error. The rows are right, but the agent then checks
   the rest by hand, which took most of the time in `type-facts`.
3. **The documented anti join fails on http4k.** Over `core/core` it stops with `RIGHT_INPUT_INCOMPLETE`, so agents ask `kast uses` for each function.
4. **Java library methods are refused.** The key of `library-uses-atomics` has no Kast answer, because a search that meets a Java library
   declaration is rejected.

## Is Kast right on these cases?

Before the sessions, Kast answered the questions itself. Where the two differed, the key was wrong each time, and its program was corrected.

| Suite | Lists or functions compared | Different |
| --- | ---: | ---: |
| `type-facts` | 16 lists, 1,005 lines | 0 |
| `untested-functions` | 1,546 functions | 2 |
| `rule-baseline` | 10 lists of entries that no longer agree | 0 |
| `library-uses`, Kotlin functions | 15 lists | 0 |
| `call-replacement` | 12 lists | 0 |

The 2 functions are an `equals` and a `toString`. Code calls these with `==` or in a string template, where the compiler gives no warning. Thus
the questions leave out `equals`, `hashCode` and `toString`.

For `rule-baseline`, the table leaves out the calls that no entry allows. Kast had each expected call, and it also lists each call of
an exceeded entry there.

## Commands

The settings are environment variables. [The provider](tool_suites_agent.py) lists them, and it stops when one is missing.
It needs Linux and root for the mount namespace.

```sh
python3 replacement_workspace.py write --out REPLACEMENT      # the project of call-replacement
python3 tool_suites.py plan                                   # the cases of each suite and their sizes
cd tool-suites
promptfoo eval -c controls.yaml --no-cache -o CONTROLS.json   # right and wrong replies; needs no model and no Kast
python3 ../tool_suites.py controls CONTROLS.json
promptfoo eval -c untested-functions.yaml --no-cache --no-table --no-write -j 1 -o RESULTS.json
promptfoo eval -c untested-functions.yaml --filter-providers '^source$' --filter-pattern konsist ...   # one arm, some cases
python3 ../tool_suites.py report RESULTS.json...
```

Build both checkouts before a run, and [install Kast from the latest main](../AGENTS.md#run-on-the-latest-main). Without the build,
Kast cannot analyze generated sources and gives partial answers. To make the cases again, see the usage text of
[`tool_suites_freeze.py`](tool_suites_freeze.py).

## Features without a suite

- **Deterministic tests decide these:** `kast edit restore`, the SARIF output, evidence classes and waivers of rules. An agent decides nothing there.
- **Kast states a limit:** Operator forms of a library function always make the answer partial.
