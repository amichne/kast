# Incremental baselines

This experiment measures which parts of a [workspace baseline](../../docs/public/baselines.mdx) one change of a repository invalidates, and what a new baseline costs. It answers the questions of issue 2081. [Findings](findings.md) has the results.

## The rig

`machine` starts another machine on this one: a home directory that is an overlay, in its own mount and process namespaces. A machine starts with an installed Kast and nothing else, so a restored part is the only thing that can save work. It needs Linux, root and a file system that supports overlayfs.

| Script | Question |
| --- | --- |
| `lab.py trial` | One change: is the answer of a consumer with the older baseline equal to the answer of a cold start? What does a new production change? |
| `lab.py chain` | How does a baseline grow when each production starts from the baseline before it? |
| `lab.py present` | What does a machine that holds one baseline transfer from another one? |
| `lab.py compare` | Which files differ between two baselines? |
| `publish.py` | What does a registry receive when only the index is new? |
| `history.py` | How many pushes of a real history need a new baseline? |
| `incompatible.py` | Does Kast refuse a baseline that differs in one fact? |
| `model.py trial` | Is an answer correct when the Gradle model comes from another checkout and an input changed? |
| `model.py move` | How much time does a moved Gradle model save in a real repository? |

[`scenarios.py`](scenarios.py) holds the two repositories, the changes, and a prediction for each change. The predictions were written before the first run. A result lists each difference from its prediction.

## How an answer is judged

- A trial compares the rows of a complete answer with the rows of a machine that started cold in the same checkout.
- `model.py trial` compares with rows that come from the sources of its fixture. It does not trust Kast for them.
- A refusal or a partial answer is safe. A complete answer without an expected row is `WRONG`.

## Run it

```shell
export LAB=/path/on/a/large/disk
sudo -E ./setup preview kotlinpoet          # or a commit of main, or a directory with build-record.json
sudo -E ./run lab.py produce --subject kotlinpoet --out "$LAB/base"
sudo -E ./run lab.py trial --subject kotlinpoet --scenario docs --base "$LAB/base/layout" --out "$LAB/docs"
sudo -E ./run lab.py report "$LAB/docs/trial.json"
```

Give each trial its own machine. The findings come from GitHub-hosted `ubuntu-24.04` runners, one runner for each trial. `model.py` uses the small repository in [`fixtures/incremental-baseline`](../../fixtures/incremental-baseline).
