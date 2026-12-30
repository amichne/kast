# Outside use: one suite for many repositories

This suite asks where Kast helps an agent: when many declarations share a name, when many modules are in scope, or both.
A new repository needs one data file and no new code.

> These 20 public functions may become `internal`. For each one, give one use outside its own module, or state that there is none.

The question needs a proof of absence, so one missed use makes the answer wrong. A use is a call or a callable reference in production
code that the compiler binds to exactly that function. Tests do not count, and the question says so.

**State: no case is drawn, and no agent session has run.** The screen and the comparison cost money, and each needs its own approval.

## Admitted repositories

The counts of http4k, Corda, ktor and Exposed are not final. Each has a profile.

## Arms and strata

`source` has search, read and shell tools. `kast` has the same, with Kast and its installed skill. All other settings are equal, and each
session has the isolation of [the tool suites](tool-suites.md#arms).

| | Narrow: 1 to 4 other modules can use them | Wide: 5 or more |
| --- | --- | --- |
| **Shared name:** 3 or more production declarations have it | `shared-narrow` | `shared-wide` |
| **Unique name:** one declaration has it, and each text match is a use | `unique-narrow` | `unique-wide` |

A name with two declarations is in no stratum. Neither is a name with one declaration that a library function also has. The module graph
of the build decides which modules can use a function.

[The hypotheses](outside-use/hypotheses.json) predict a gain in the two `shared` strata, and use the `unique` strata as the control.

## The answer key

No expected line comes from Kast. One build marks every production function with `@Deprecated`, and each compiler warning then names a
function and a line that uses it. The class files of the same build are the second source. A function can be in a case only when both sources
name the same modules. `admit` gives `KEY_DISAGREES` when they differ for more than 2% of the functions.

One rule leaves out the same functions in each stratum. [`LeftOut`](outside_use_key.py) names each reason, such as `INLINE`, because
class files hold no call of an inline function. The result of `admit` counts each reason.

The key does not see each module. A build can leave one out, or compile it against a published copy of the project. A profile lists such a
directory as a blind spot, and the question leaves it out too. When the build leaves out a module that the profile does not list, no name
that occurs there is in a case.

## Add a repository

Write `outside-use/profiles/NAME.json`:

| Key | Content |
| --- | --- |
| `repository`, `revision` | The URL and the full commit ID |
| `jdk`, `toolchains` | The JDK that runs Gradle, and the other JDKs that the build needs |
| `build` | The Gradle arguments that compile all production code |
| `source_roots`, `class_directories` | The production sources and their class files, from the directory of a module |
| `classpaths` | The configurations that name the modules a production source set can use |
| `blind_spots` | The directories where the key cannot see a use, each with its reason |

`admit` gives one of these results:

| Result | Meaning |
| --- | --- |
| `ADMITTED` | There is one case or more in each stratum, and Kast is ready |
| `INVALID_PROFILE`, `CHECKOUT_NOT_READY`, `MISSING_JDK` | An input is wrong |
| `BUILD_FAILED` | The build stopped. The result has the first compiler error or the reason from Gradle |
| `KEY_DISAGREES` | The two sources of the key do not agree in this repository |
| `TOO_FEW_FUNCTIONS` | A stratum has no complete case. The result names it |
| `KAST_NOT_READY` | Kast cannot open the project |

## Grades

The four grades are those of [the tool suites](tool-suites.md#grades). Any use outside the module is a right answer. A false "none", a
use in the same module, an invented use and a missing function are each wrong. `controls.yaml` proves this for each drawn case without a model.

## Commands

The checkouts go in one directory, and each has the name of its profile. `JAVA_HOME_17` and `JAVA_HOME_21` name the JDKs of a profile.
[The provider](outside_use_agent.py) lists the settings of a session.

```sh
python3 outside_use_admit.py admit --profile outside-use/profiles/NAME.json --checkout CHECKOUTS/NAME --work WORK/NAME
python3 outside_use_admit.py draw --set screen --cases NAME=N --work WORK/NAME
python3 outside_use_admit.py compare --set screen --repository NAME --checkout CHECKOUTS/NAME
python3 outside_use.py plan                                   # the drawn cases
cd outside-use
promptfoo eval -c controls.yaml --no-cache -o CONTROLS.json   # needs no model and no Kast
python3 ../outside_use.py controls CONTROLS.json
```

After the approval of the screen:

```sh
promptfoo eval -c screen.yaml --no-cache --no-table --no-write -j 1 -o SCREEN.json
python3 ../outside_use.py screen SCREEN.json                  # the cases in each stratum that source did not answer
```

The screen sets the number of cases. `draw --set comparison` then takes new functions only, so the screened cases do not count.
`outside_use.py design` writes the file that `benchmark_design.py check` must call `READY` before the first counted session.
