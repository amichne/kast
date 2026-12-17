# Kast

[![Ask DeepWiki](https://deepwiki.com/badge.svg)](https://deepwiki.com/amichne/kast)

**Find the call your diff missed, even when the code still compiles.**

Kast brings IntelliJ IDEA’s analysis of your Gradle project to your terminal and coding agent.
It shows you where a Kotlin or Java function is used and whether the list is complete in the scope you chose.

You change `transfer` to take the destination account first. Which calls need to change?

![After transfer changes from (from, to) to (to, from), kast affected --base main points to Settlement.kt line 118 and TransferTest.kt line 40 outside the diff.](docs/public/images/value/diff-review.svg)

- `Settlement.kt:118` calls `transfer(buyer, seller)`. Now the seller pays the buyer.
- `TransferTest.kt:40` calls `transfer(from = buyer, to = seller)`. The buyer still pays the seller because the test names both arguments.

[`kast affected --base main`](https://kast.michne.com/review-changes) gives you both lines to review.
You or your agent decide which call needs a fix.

## Questions you can now ask

- **[Where is this Java getter used?](https://kast.michne.com/find-uses)** Kast finds `order.total` in Kotlin when you look up `Order.getTotal()`. It lists `invoice.getTotal()` under a different method.
- **[Does `app` still use `legacy`?](https://kast.michne.com/module-boundaries)** Even an import counts. A complete, empty result rules out static references from `app` to `legacy` in the sources you checked.
- **[Which public functions have no direct test calls?](https://kast.michne.com/test-calls)** Compare public functions with the ones tests call. A test might still reach a function indirectly.
- **[Where does this value go?](https://kast.michne.com/value-flow)** Follow a customer’s email address to the call that sends it and see where the trace stops.
- **[Who runs this lambda?](https://kast.michne.com/lambda-callers)** See which function invokes a stored callback, or inspect the source when Kast cannot establish who runs it.

## Get started

Use an Apple silicon Mac or Linux x86-64. Kast supplies Java and the IntelliJ runtime.
You can work entirely in the terminal.

1. Install the latest stable build.

   ```shell
   /bin/bash -c "$(curl -fsSL https://raw.githubusercontent.com/amichne/kast/main/install.sh)"
   ```

   If your shell cannot find `kast`, add the directory the installer prints to your `PATH` and open a new terminal.

2. Choose a Gradle project whose build code you trust. The first query grants trust to that root and runs Gradle with your permissions.
   Run this from the project root, replacing `transfer` with the name of a function you know.

   ```shell
   kast find transfer --fields lines,tests
   ```

   Import and indexing can take several minutes.
   Check the declaration, its uses and [whether the answer is complete](https://kast.michne.com/answers).

To use Claude Code, Codex, GitHub Copilot or Pi, run `kast agent install` if you skipped [agent setup](https://kast.michne.com/agents) during installation. Start a new session in your project.

## Check it on your code

On a branch with a Kotlin or Java change, replace `main` with your base revision.

```shell
kast affected --base main
```

You can also ask your agent to review the change.

> Use Kast to review my changes against main. Check each use outside the diff. For each one that breaks, show me the file, line and reason. Tell me what you couldn’t verify.

[Try the parameter swap](https://kast.michne.com/review-changes#try-a-parameter-swap) or [choose another question](https://kast.michne.com/use).

## Measured, with a method you can run

In a [comparison with the Kotlin compiler](experiments/answer-truth/compiler-oracle.md), Kast 0.0.5419 checked uses of 673 declarations in [http4k](https://github.com/http4k/http4k) `core/core`.
All 659 answers marked complete matched the compiler’s results in that module. Kast left 14 questions open.
Whole-word search found the exact uses for 227 declarations. The [experiment](experiments/answer-truth/README.md) includes the commands to repeat the comparison.

## Limits

Kast checks static relationships in the Gradle project it imported. Even a complete answer cannot rule out uses that occur only at runtime through reflection or dependency injection. Maven projects are unsupported.

## Learn more

- [Read an answer](https://kast.michne.com/answers) before reporting a complete list or an empty result.
- [Write and check a declared effect set](https://kast.michne.com/callbacks) for a verified callback.
- [Look up commands and exit codes](https://kast.michne.com/reference) or [troubleshoot a failure](https://kast.michne.com/fix-errors).
- [Contribute to Kast](docs/development.md)

Kast uses the [GNU General Public License v3.0 only](LICENSE).
Report security issues through [private vulnerability reporting](https://github.com/amichne/kast/security/advisories/new).

## Repository entrypoints

Use `install.sh` for installation and [the public documentation](docs/public/index.mdx) for product guidance.
Contributors can discover public files with `bin/kast-repo list` and read them with `bin/kast-repo read <path>`.
Explicit `--internal` expansion includes private implementation.
The [engineering guide](AGENTS.md) routes source work and explains its evidence limits.
