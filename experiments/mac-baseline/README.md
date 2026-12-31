# Mac baseline

This experiment tests one claim: a Mac can prepare Kast's Gradle home and index, and a second, new Mac can restore them and give a correct and complete answer.

Kast on Homebrew is the only product that it uses. Kast and [KotlinPoet](https://github.com/square/kotlinpoet) are the subjects, each at a pinned commit in [`subjects/`](subjects/).

## Rule for the paths

An index holds absolute paths of libraries and JDKs. `kast index import` therefore requires the same IDE distribution, workspace store and Gradle home on both machines. The home directory of a Mac has the name of its user, so two developers never have equal paths.

The experiment gives Kast one neutral home, `/Users/Shared/kast-baseline`, through `HOME`. No other process gets that value. The checkout paths differ on purpose.

## Jobs

| Job | What it does |
| --- | --- |
| Produce | Installs Kast, answers from nothing, then exports both index archives and the allowed parts of the Gradle home |
| Answer, `cold` | A new Mac answers from nothing. This is the reference |
| Answer, `index` | A new Mac restores the Gradle distribution, modules, transforms, generated JARs and the portable index |
| Answer, `model` | As `index`, with the private Gradle model |
| Answer, `project` | As `model`, with the other outputs of Gradle |
| Answer, `linux-gradle` | As `index`, with a Gradle home that a Linux runner produced |
| Refuse | Imports for another home, from Linux and with a damaged byte must fail and write no seed. The same archive must then pass |
| Report | Compares each answer with the cold one |

The timed question is `kast uses` for one class of the subject. [`answers.py`](answers.py) refuses an answer that is partial, that lists another number of rows than its total, or that lacks a reviewed use. The report then compares each file, line and context with the cold answer.

Each restored job blocks the artifact hosts in `/etc/hosts` before it opens the workspace. Thus the first answer also proves that the baseline is sufficient. The cold job blocks them after its first answer.

After the clock stops, each answer job also:

1. asks a second question. For KotlinPoet it needs the common standard library, which a restore can miss while the first answer stays complete;
2. makes one edit that removes a known use and adds one other, so the count stays equal and only a fresh answer passes;
3. stops the Host and asks again;
4. asks both questions in a new sibling worktree.

## Run it

[`mac-baseline.yml`](../../.github/workflows/mac-baseline.yml) runs on a push to a branch that changes this directory, and on request. It uses standard hosted runners, which have no charge for a public repository.

The head of [`mac_baseline.py`](mac_baseline.py) lists the commands and settings. A local run needs an absent `MAC_BASELINE_HOME`, because each job starts from nothing. Leave `MAC_BASELINE_BLOCK` unset on your own machine.

## Limits

- Two questions for each subject do not prove the whole workspace. The results before the second question do not show the gap of [issue 2110](https://github.com/amichne/kast/issues/2110).
- The workflow measures hosted Macs with 3 processors and 7 GB of memory. One trial on a developer's Mac is in [`results/`](results/README.md).
- The peak memory adds the resident memory of each process, so shared pages count more than once.
- The block stops the listed artifact hosts only. It is not a full loss of the network.
