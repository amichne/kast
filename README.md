# Kast

[![Ask DeepWiki](https://img.shields.io/badge/Ask-DeepWiki-2454C6)](https://deepwiki.com/amichne/kast)

**Ask your Kotlin and Java code questions that search cannot answer, and get answers you can check.**

Kast runs IntelliJ IDEA's analysis of your Gradle project, with no IDE window, for your coding agent and your terminal.
Each answer is a set that the compiler resolves, and each answer says if that set is complete.
Complete sets combine: you can subtract, intersect, and join them, and the result is exact too.

![Nine public functions in orders, minus six functions that tests call, gives three public functions that no test calls. Each set is complete.](docs/public/images/value/set-algebra.svg)

## Questions you can now ask

- **[Which public functions have no direct test calls?](https://kast.michne.com/test-calls)** Subtract the functions your tests call from the public functions in production.
- **[Does `app/` still use `legacy/`?](https://kast.michne.com/module-boundaries)** Check imports, constructors and type uses across a module boundary.
- **[Which uses did my diff leave untouched?](https://kast.michne.com/review-changes)** `kast affected --base main` lists each one by file and line.
- **[Where does this value go?](https://kast.michne.com/value-flow)** Follow it through returns, arguments and property reads, and see where the path stops.
- **[Which code runs this lambda?](https://kast.michne.com/lambda-callers)** Distinguish the function that stores it from the one that invokes it.

When Kast cannot prove an answer complete, the answer says so and names the reason. It does not guess.
[Browse all questions](https://kast.michne.com/use) to find the command and what its answer proves.

## Measured, with a method you can run

On 673 declarations in [http4k](https://github.com/http4k/http4k) `core/core`, compared with the uses that the Kotlin compiler itself reports:

- Kast 0.0.5825 gave 671 complete answers, and 0 were wrong. The other 2 said that they were not complete, and why.
  This result is for one workspace, http4k `core/core`, and one build. It is not a bound for other repositories.
- Whole-word text search found the exact set of uses for 227 of the 673.

The [answer-truth suite](experiments/answer-truth/README.md) records the build, the cases, and the commands to run it again.

## Check it on your code

Add a function's name to a comment, then add a real call. Run `kast find NAME` after each change.
The comment shows up as a text match. Only the call adds a use.
[Check it yourself](https://kast.michne.com/#check-it-yourself) gives two more tests: plant a use across a module boundary, and leave one call out of a diff.

## Get started

You need an Apple silicon Mac or a Linux x86-64 machine, a Gradle project with Kotlin or Java sources, and a coding agent such as Claude Code or Codex.
Kast supplies its runtime. You do not need desktop IDEA, Python, or uv.

Java support is narrower than Kotlin support. Kast finds uses of Java declarations, including Kotlin property reads of Java getters.
It cannot select a Java field yet, it does not list the calls inside a Java method, and it checks diagnostics and makes edits in Kotlin files only.

1. Install Kast. On a Mac, use [Homebrew](https://brew.sh):

   ```shell
   brew install amichne/tap/kast
   kast install
   ```

   On Linux, including CI, run the installer:

   ```shell
   /bin/bash -c "$(curl -fsSL https://raw.githubusercontent.com/amichne/kast/main/install.sh)"
   ```

   If your shell on Linux cannot find `kast`, add `~/.local/bin` to your `PATH`, then open a new terminal.

2. Connect your agent. The plugin for Claude Code, Codex, GitHub Copilot, and Pi holds the Kast skill and a session hook:

   ```shell
   kast agent install
   ```

   Then start a new agent session in your project. [Agent setup](https://kast.michne.com/agents) covers other agents.

3. From a project root whose build code you trust, ask about one of your declarations:

   ```shell
   kast find submitOrder
   ```

   The first query grants trust to that exact root and starts its private Host. It can take several minutes for Gradle import and indexing.

[Set up Kast](https://kast.michne.com/#set-up) explains each step.
Queries use installed runtime bytes without contacting release servers. Your Gradle build can still need network access.

## Limits

Kast answers from static compiler resolution. Reflection, dependency injection, and other uses that only exist at run time are outside every answer.
It reads Gradle projects, not Maven projects.

## Learn more

- [Read an answer](https://kast.michne.com/answers) before reporting a complete list or an empty result.
- [Write and check a declared effect set](https://kast.michne.com/callbacks) for a verified callback.
- [Look up commands and exit codes](https://kast.michne.com/reference) or [troubleshoot a failure](https://kast.michne.com/fix-errors).
- [Contribute to Kast](docs/development.md)

Kast uses the [GNU General Public License v3.0 only](LICENSE).
Report security issues through [private vulnerability reporting](https://github.com/amichne/kast/security/advisories/new).

## Repository entrypoints

Use Homebrew on a Mac or `install.sh` on Linux for installation, and [the public documentation](docs/public/index.mdx) for product guidance.
Contributors can discover public files with `bin/kast-repo list` and read them with `bin/kast-repo read <path>`.
Explicit `--internal` expansion includes private implementation.
The [engineering guide](AGENTS.md) routes source work and explains its evidence limits.
