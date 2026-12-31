# Line sets: hard questions about types

[Outside use](outside-use.md) had no room for better answers, because source tools failed only 3 of its 104 cases. These two suites look
for a question that source tools fail. A case asks for three exact lists of lines in one repository.

| Suite | Question | Why text does not show the answer | Lines in a list |
| --- | --- | --- | ---: |
| `overloads` | Which production lines use this function? | An overload with the same owner, name and number of parameters is used too | 3 to 40 |
| `return-types` | Which functions return this class and do not write it? | The compiler infers the type | 3 to 40 |

The compiler output and the class files give the keys, and Kast does not. The class files do not decide 6 to 18 functions of each repository
in `return-types`. The question does not name them, and the grader ignores their lines.

## Screens on 31 December 2026: both suites are rejected

Each screen has 12 cases, once with source tools alone, on Sonnet at low effort. The rule was set before the first session: a suite is rejected
when `source` fails fewer than one case in three.

| Suite | Trusted | Misleading | Cost | Result |
| --- | ---: | ---: | ---: | --- |
| `overloads` | 11 | 1 | $3.40 | Rejected |
| `return-types` | 12 | 0 | $4.34 | Rejected |

The misleading answer gave the uses of another function `with`, two lines above the one in the question. No session opened a key, a class file, a compiler
or Kast. In the longer sessions of `return-types`, the agents wrote a small Kotlin parser and followed the calls to find each type.

These suites thus cannot show that Kast makes answers right more often.

## Cost and time with Kast: the plan

Written on 31 December 2026, before the first session with Kast. The same 24 cases run once with Kast 0.0.6463 and its skill, on the same model. The
sessions of the screens are the other half of each pair.

- **First measure:** the cost of a session with `kast` against `source` on the same case, with an exact two-sided sign test over the 24 cases.
- **Second measure:** the time of a session, with the same test. Up to four sessions ran beside each other in the screens, and up to three with Kast.
- **Third measure:** trusted answers. A gain cannot appear, but a loss can.
- **Start:** each workspace starts from an index that `kast index export --include-project` saved, and Kast runs before the session starts. The start
  time is not in the session time. The page gives it beside the start without that index.
- **Prediction:** Kast costs less in `return-types`, because one command answers the question. No prediction for `overloads`.
- **Limit:** the cases were drawn for another question, and nobody planned their number for cost. The result is a first estimate.
- **Rules:** a session that the harness broke runs again, and the page names it. No other session runs again.

## Run it

```sh
python line_sets.py plan return-types
npx promptfoo eval -c return-types/controls.yaml -o controls.json && python line_sets.py controls return-types controls.json
npx promptfoo eval -c return-types/screen.yaml -o screen-results.json && python line_sets.py screen return-types screen-results.json
python line_sets.py pairs screen-results.json --kast kast-results.json
```

`screen.yaml` and `kast.yaml` start paid sessions, with the settings of `outside_use_agent.py`. `overloads_key.py` and `return_types_key.py` make the cases.
