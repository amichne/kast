# Outside use: one suite for many repositories

This suite asks where Kast helps an agent: when many declarations share a name, when many modules are in scope, or both.
A new repository needs one data file and no new code.

> These 20 public functions may become `internal`. For each one, give one use outside its own module, or state that there is none.

The question needs a proof of absence, so one missed use makes the answer wrong. A use is a call or a callable reference in production
code that the compiler binds to exactly that function. Tests do not count, and the question says so.

**In the median case, Kast makes the answer about 23% cheaper when the name is shared, and about 29% more expensive when it is unique.**
The comparison does not show that answers are more often right with Kast, because `source` was wrong in only 3 of 104 cases.

## What the comparison shows

[The comparison](outside-use/comparison.json) has 104 cases from ten repositories, and each case ran once in each arm:

| Stratum, 26 cases each | Trusted, `source` | Trusted, `kast` | Cost, `source` | Cost, `kast` | Kast cheaper | Median change of the cost |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `shared-wide` | 23 | 25 | $8.54 | $6.37 | 20 of 26 | -23% |
| `shared-narrow` | 26 | 26 | $6.55 | $4.96 | 23 of 26 | -22% |
| `unique-wide` | 26 | 26 | $2.22 | $2.87 | 3 of 26 | +30% |
| `unique-narrow` | 26 | 26 | $2.15 | $2.76 | 3 of 26 | +29% |

The report compares these results with [the design](outside-use/design.json), which was frozen before the first session:

| Hypothesis | Result | Reason |
| --- | --- | --- |
| Compiler identity lowers the cost for a shared name | `GAIN` and `LOCALIZED` in both `shared` strata (p = 0.037 for wide and 0.0004 for narrow, corrected) | The cost falls only where text matches mix several declarations |
| Compiler identity makes more answers trusted | `NO_HEADROOM` | `source` failed 3 of 26 cases in `shared-wide` and none in the other strata |
| That gain is larger in a wide scope | `NO_HEADROOM` | The same |

- **The control moved the other way.** For a unique name a text search is already an answer, so Kast adds cost, about $0.02 for each session.
  The text of the skill causes about 60% of it: it adds 3,347 tokens to the prompt of each session, and a session pays for them also when it does
  not use Kast. This share is an estimate from the recorded tokens and prices. The agent ran no Kast command in 24 of these 52 sessions, and it
  ran one in each of the 52 sessions of the `shared` strata.
- **Kast was slower.** The median session took 68 seconds with Kast and 55 without it in `shared-wide`, and 49 and 44 in `shared-narrow`.
- **The three wrong answers of `source`** are two in usvm and one in 2p-kt. Each names a call of another function or overload as a use.
- **The one wrong answer of `kast`** is in waltid-identity. Kast gave the complete list of 61 uses of `createAccessTokenRequest`, with no use in
  the production code of another module. The agent then trusted a text match of another overload more than that list.

These are 208 sessions of 31 December 2026 with Claude Sonnet at low effort, for $36.41, with Kast 0.0.6463 (`main` at `c8b0f235`). No session
was void or repeated. [The table of the sessions](outside-use/comparison.tsv) and the digest
`2affa9d903fe352513baf7e391c99f8ef067bea68cbb989c6a802ac39d6065d8` reproduce the report. The result is for one model and one question.

**Do not repeat this comparison to show more trusted answers.** At 3 wrong answers in 26 cases, a stratum needs at least 68 cases even if Kast
corrects each one and adds none, and the pool has 11 left. A harder question, or an agent that fails more often, can show it.

### Each repository

**In each of the ten repositories, Kast lowers the cost for shared names and raises it for unique names.** The two costs are `source` and `kast`, with the change of the sum:

| Repository | Cases | Trusted, `source` | Trusted, `kast` | Cost, shared names | Kast cheaper | Cost, unique names | Kast cheaper |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| http4k | 16 | 16 | 16 | $2.54, $1.61 (-37%) | 8 of 8 | $0.81, $0.87 (+7%) | 2 of 8 |
| Corda | 12 | 12 | 12 | $1.74, $1.21 (-30%) | 5 of 6 | $0.50, $0.75 (+51%) | 0 of 6 |
| ktor | 12 | 12 | 12 | $2.01, $1.46 (-27%) | 5 of 6 | $0.42, $0.58 (+40%) | 0 of 6 |
| usvm | 12 | 10 | 12 | $1.88, $1.54 (-18%) | 5 of 6 | $0.47, $0.67 (+42%) | 0 of 6 |
| waltid-identity | 12 | 12 | 11 | $1.69, $1.52 (-10%) | 4 of 6 | $0.52, $0.68 (+31%) | 1 of 6 |
| 2p-kt | 8 | 7 | 8 | $1.47, $1.05 (-28%) | 4 of 4 | $0.37, $0.45 (+23%) | 1 of 4 |
| keel | 8 | 8 | 8 | $0.84, $0.68 (-19%) | 3 of 4 | $0.27, $0.36 (+35%) | 1 of 4 |
| ksmt | 8 | 8 | 8 | $0.83, $0.65 (-22%) | 3 of 4 | $0.34, $0.44 (+30%) | 1 of 4 |
| lets-plot | 8 | 8 | 8 | $0.87, $0.83 (-4%) | 2 of 4 | $0.37, $0.43 (+16%) | 0 of 4 |
| linea | 8 | 8 | 8 | $1.23, $0.78 (-36%) | 4 of 4 | $0.31, $0.39 (+27%) | 0 of 4 |

A repository has 4 to 8 cases in each half of the table, so its own percentage is rough.

## What the screen showed

[The screen](outside-use/screen.json) has 6 cases in each stratum: one from each of http4k, keel, ktor, lets-plot, linea and usvm.

`source` alone answers most cases. It gives a wrong answer only where a shared name meets a wide scope:

| Stratum | Trusted answers from `source` |
| --- | ---: |
| `shared-wide` | 4 of 6 |
| `shared-narrow` | 6 of 6 |
| `unique-wide` | 6 of 6 |
| `unique-narrow` | 6 of 6 |

Both wrong answers name a call of another overload: `formUrlEncodeTo` in ktor and `persistentHashMapOf` in usvm. A question can name one overload
of several, and text search does not separate them.

These are 24 sessions of 30 December 2026 with Claude Sonnet at low effort, for $5.15, on `main` at `fc1c8bac`. Kast did not take part.
Six cases in a stratum are few. The comparison then found 3 wrong answers in 26 cases of `shared-wide`, about one in nine.

## Admitted repositories

These are the results of 30 December 2026 with Kast 0.0.6379, and of 31 December with Kast 0.0.6455 (`main` at `6a779440`) for
waltid-identity and Corda. A count gives the functions with a use outside their module, and those without. The
scarcest stratum decides the cases of a repository, because each one gives the same number to each stratum.

| Repository | Result | Cases in each stratum | `shared-wide` | `shared-narrow` | `unique-wide` | `unique-narrow` | The two sources of the key differ |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| http4k | `ADMITTED` | 7 | 255 / 605 | 78 / 415 | 91 / 183 | 14 / 169 | 3 of 3,091 |
| usvm | `ADMITTED` | 6 | 66 / 108 | 31 / 198 | 75 / 120 | 53 / 412 | 16 of 1,505 |
| ktor | `ADMITTED` | 4 | 257 / 479 | 8 / 82 | 181 / 163 | 10 / 82 | 9 of 1,899 |
| keel | `ADMITTED` | 3 | 71 / 70 | 8 / 106 | 91 / 119 | 23 / 181 | 18 of 1,024 |
| lets-plot (`letsplot`) | `ADMITTED` | 3 | 634 / 817 | 137 / 84 | 335 / 702 | 6 / 93 | 2 of 3,601 |
| linea | `ADMITTED` | 3 | 79 / 71 | 36 / 134 | 76 / 84 | 20 / 134 | 6 of 1,022 |
| ksmt | `ADMITTED` | 2 | 61 / 273 | 7 / 160 | 233 / 467 | 4 / 390 | 5 of 1,852 |
| 2p-kt (`tuprolog`) | `ADMITTED` | 2 | 104 / 255 | 4 / 55 | 75 / 99 | 17 / 74 | 7 of 1,016 |
| waltid-identity (`waltid`) | `ADMITTED` | 7 | 130 / 388 | 32 / 142 | 329 / 511 | 35 / 363 | 19 of 3,053 |
| Corda | `ADMITTED` | 6 | 228 / 604 | 13 / 165 | 239 / 437 | 27 / 168 | 20 of 2,691 |
| Exposed | `TOO_FEW_FUNCTIONS` | 0 | 150 / 472 | 0 / 242 | 43 / 95 | 0 / 10 | 6 of 1,403 |

- **waltid-identity and Corda:** two projects share a source folder there, and Kast before 0.0.6455 refuses such a build
  ([#2048](https://github.com/amichne/kast/issues/2048)).
- **Exposed:** no narrow function has a use outside its module, so it has no case in two strata.

These repositories have no profile, because each gave no key:

| Repository | Reason |
| --- | --- |
| UTBotJava | Its build writes a new year into `utbot-intellij-main/src/main/resources/settings.properties`, so the checkout is no longer the revision |
| smithy-rs | No narrow function has a use outside its module |
| arc | One stratum has no complete case |
| corda-runtime-os | Its dependencies need an account |

### How many cases the comparison has

A case has 18 functions without a use and 2 with one. A plan of 8 of 20 would leave 1 case in `unique-narrow` for http4k and none for ktor, because
few functions with a unique name and a narrow scope have a use in the production code of another module.

| Cases | In each stratum |
| --- | ---: |
| In the pool | 43 |
| In the screen | 6 |
| In the comparison | 26 |
| Not used | 11 |

The number that the comparison needed follows from how often `source` gives a wrong answer. For 80% power on trusted answers, if Kast corrects
each wrong answer and adds none:

| `source` fails | 1 in 2 | 1 in 3 | 1 in 4 | 1 in 6 |
| --- | ---: | ---: | ---: | ---: |
| Cases needed in each stratum | 17 | 26 | 35 | 53 |

- **`shared-wide`** failed 1 in 3, so the comparison took 26 cases.
- **`shared-narrow`** failed 0 of 6. No number of cases in this pool can show more trusted answers there, so the comparison tested only its cost.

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
name the same modules. The call that a class gets for a default function of an interface is no use, because no source line has it. `admit` gives `KEY_DISAGREES` when they differ for more than 2% of the functions.

One rule leaves out the same functions in each stratum. [`LeftOut`](outside_use_key.py) names each reason, such as `INLINE`, because
class files hold no call of an inline function. The result of `admit` counts each reason.

The key does not see each module. A build can leave one out, or compile it against a published copy of the project. A profile lists such a
directory as a blind spot, and the question leaves it out too. When the build leaves out a module that the profile does not list, no name
that occurs there is in a case.

## Is Kast right on these cases?

`compare` asked Kast 0.0.6463 for the production uses of each function in the comparison, and compared the lines outside the module with the key.
**No list was different from the key.**

| Repository | Functions | The same list, and Kast calls it complete | A different list | No list |
| --- | ---: | ---: | ---: | ---: |
| http4k | 320 | 320 | 0 | 0 |
| Corda, usvm | 240 each | 240 each | 0 | 0 |
| keel, linea | 160 each | 160 each | 0 | 0 |
| waltid-identity | 240 | 237 | 0 | 3 |
| lets-plot | 160 | 159 | 0 | 1 |
| ksmt | 160 | 158 | 0 | 2 |
| 2p-kt | 160 | 154 | 0 | 6 |
| ktor | 240 | 175 | 0 | 65 |

Kast gives no list for the 65 functions of ktor because it cannot read all files that hold the name (`SOURCE_NOT_IMPORTED`). The
`gradle.properties` of ktor leaves native targets out of the import by default, so Kast correctly does not call the search complete.
The cases stayed in the suite, and the `kast` arm could lose there. All its 12 answers in ktor were right.

## Add a repository

Write `outside-use/profiles/NAME.json`:

| Key | Content |
| --- | --- |
| `repository`, `revision` | The URL and the full commit ID |
| `jdk`, `toolchains` | The JDK that runs Gradle, and the other JDKs that the build needs |
| `build` | The Gradle arguments that compile all production code |
| `source_roots`, `class_directories` | The production sources and their class files, from the directory of a module |
| `classpaths` | The configurations that name the modules a production source set can use |
| `ignored_files` | The text of each file that the build needs and that Git ignores, such as `local.properties`. It is empty for most repositories |
| `blind_spots` | The directories where the key cannot see a use, each with its reason |

`admit` gives one of these results:

| Result | Meaning |
| --- | --- |
| `ADMITTED` | There is one case or more in each stratum, and Kast is ready |
| `INVALID_PROFILE`, `CHECKOUT_NOT_READY`, `MISSING_JDK` | An input is wrong |
| `BUILD_FAILED` | The build stopped. The result has the first compiler error or the reason from Gradle |
| `BUILD_CHANGES_SOURCES` | The build changed a tracked file. The result names it |
| `KEY_DISAGREES` | The two sources of the key do not agree in this repository |
| `TOO_FEW_FUNCTIONS` | A stratum has no complete case. The result names it |
| `KAST_NOT_READY` | Kast cannot open the project |

Leave `org.gradle.java.home` out of the Gradle user home when the Gradle version of the repository runs on the Java 25 of Kast.
`org.gradle.java.installations.paths` there must name the toolchains of the profile. A machine with little memory needs one open repository at a time.

Five builds need more:

- **Corda** has Gradle 7.6.4, which does not run on Java 25. Without `org.gradle.java.home`, Kast gives `NO_COMPATIBLE_LOCAL_JDK` when it does not
  find a JDK 17 by itself, such as one of a version manager. Set the property to the JDK of the profile.
- **waltid-identity** can need more than the 17 minutes that Kast gives a preparation. One run stopped there, after an import of 10 minutes.
  The admission had `KAST_WORKSPACE_PREPARATION_WAIT=2400000`, which is 40 minutes.
- **linea** installs `go-corset` below the Go directory of the user and then calls it by name, so `PATH` must have that directory. Kast opens it only
  with `org.gradle.tooling.parallel=false` in the Gradle user home ([#2071](https://github.com/amichne/kast/issues/2071)).
- **ktor** gets its dependencies through `cache-redirector.jetbrains.com`. A network that refuses this host needs an init script that puts the direct URL in its place.
- **lets-plot** downloads the Kotlin/Native compiler. Behind a proxy, `gradle.properties` in the Gradle user home must have the proxy settings,
  because the Gradle process of Kast does not read `JAVA_TOOL_OPTIONS`.

## Grades

The four grades are those of [the tool suites](tool-suites.md#grades). Any use outside the module is a right answer. A false "none", a
use in the same module, an invented use and a missing function are each wrong. `controls.yaml` proves this for each drawn case without a model:
all 896 replies to the drawn cases got the right grade.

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

Before the first paid session, `check` proves for each repository that a session cannot read the key or another project. It asks no model:

```sh
python3 outside_use_agent.py check source kast
```

After the approval of the screen:

```sh
promptfoo eval -c screen.yaml --no-cache --no-table --no-write -j 1 -o SCREEN.json
python3 ../outside_use.py screen SCREEN.json                  # the cases in each stratum that source did not answer
```

The screen sets the number of cases. `draw --set comparison` then takes new functions only, so the screened cases do not count.
`outside_use.py design` writes the file that `benchmark_design.py check` must call `READY` before the first counted session.

After the counted sessions, `results` makes the table that `benchmark_design.py report` reads:

```sh
promptfoo eval -c comparison.yaml --no-cache --no-table --no-write -j 1 -o COMPARISON.json
python3 ../outside_use.py results COMPARISON.json --out comparison.tsv
```
