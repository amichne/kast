# Mac baseline

This experiment tests one claim: a new Mac can restore the published baseline of a project, and a developer then gets correct and complete answers in all usual situations.

Kast and [KotlinPoet](https://github.com/square/kotlinpoet) are the subjects. [`subjects/`](subjects/) pins the commit, the baseline and the questions of each. The [workspace baseline workflow](../../config/workspace-baseline/README.md) produced the baselines on hosted Macs. It also verified the one of KotlinPoet on a second Mac without a network. The one of Kast has no such proof yet.

## Jobs

| Job | What it does |
| --- | --- |
| Answer, `cold` | A new Mac answers from nothing. This is the reference |
| Answer, `restored` | A new Mac runs `kast workspace prepare --from REFERENCE --baseline required`, then answers |
| Report | Compares each answer with the cold one |

Homebrew installs Kast. An index works only at the home path that made it, so the experiment gives Kast the home of the producer, `/Users/Shared/kast-baseline`, through `HOME`. No other process gets that value. The checkout path differs on purpose.

The timed question is `kast uses` for one class of the subject. [`answers.py`](answers.py) refuses an answer that is partial, that lists another number of rows than its total, or that lacks a reviewed use. The report then compares each file, line and context with the cold answer.

After the clock stops, each job also:

1. asks a second question. For KotlinPoet it needs the common standard library, which a restore can miss while the first answer stays complete;
2. makes one edit that removes a known use and adds one other, so the count stays equal and only a fresh answer passes;
3. blocks the artifact hosts in `/etc/hosts`, stops the Host and asks again;
4. asks both questions in a new sibling worktree.

The `restored` job also requires that a Kast home at another path refuses the baseline, and that neither the checkout nor the sibling indexes a restored library or JDK file again. Libraries that the import of a multiplatform build writes into the checkout count apart, because no baseline can hold them.

## Run it

[`mac-baseline.yml`](../../.github/workflows/mac-baseline.yml) runs on request. It uses standard hosted runners, which have no charge for a public repository. `MAC_BASELINE_BUILD` must name the build that produced the baselines.

The head of [`mac_baseline.py`](mac_baseline.py) lists the commands and settings. A local run needs an absent `MAC_BASELINE_HOME`, because each job starts from nothing. Leave `MAC_BASELINE_BLOCK` unset on your own machine. The preview catalog keeps only the newest builds. For an older one, download its files from its release and set `MAC_BASELINE_PRODUCT`.

## Limits

- Two questions for each subject do not prove the whole workspace.
- One trial for each arm is an observation. The [first-answer harness](../first-answer/README.md) compares times.
- The peak memory adds the resident memory of each process, so shared pages count more than once.
- The block stops the listed artifact hosts only. The baseline workflow proves the build and the answer without a network.
