# Kast

[![Ask DeepWiki](https://img.shields.io/badge/Ask-DeepWiki-2454C6)](https://deepwiki.com/amichne/kast)

**Which `get` does `orders[id]` call?** Searching for `get` misses that line. The Kotlin compiler resolves the call from the types of `orders` and `id`.

Kast gives you IntelliJ IDEA’s compiler analysis of Kotlin and Java in a Gradle project. Ask your coding agent to find every call to that overload, or run Kast in your terminal.

Kast reports whether a search is complete for the scope you chose. You can combine sets of declarations to answer another question. For example, take the public functions in a module and subtract the ones its tests call directly. If the list of test calls is incomplete, Kast refuses the subtraction.

![Of nine public functions in orders, tests call six directly. The three left are cancel, refund and reprice.](docs/public/images/value/set-algebra.svg)

## Questions you can now ask

- **[Which public functions have no direct test calls?](https://kast.michne.com/test-calls)** Subtract the functions your tests call from the public functions in production.
- **[Does `app/` still use `legacy/`?](https://kast.michne.com/module-boundaries)** Check imports, constructors and type uses across a module boundary.
- **[Which uses did my diff leave untouched?](https://kast.michne.com/review-changes)** `kast affected --base main` lists each one by file and line.
- **[Where does this value go?](https://kast.michne.com/value-flow)** Follow it through returns, arguments and property reads, and see where the path stops.
- **[Which code runs this lambda?](https://kast.michne.com/lambda-callers)** Distinguish the function that stores it from the one that invokes it.

[Browse tasks](https://kast.michne.com/use) to see what to ask and how to check the answer.

## How often did the search match the compiler?

We compared the call sites found by Kast and whole-word search with those the Kotlin compiler reported for 673 declarations in [http4k](https://github.com/http4k/http4k) `core/core`. We excluded imports and callable references.

- Kast 0.0.5825 returned the exact set of call sites for 671 declarations. It couldn’t give a complete answer for the other two.
- Whole-word search returned the exact set for 227 declarations.

These results cover one module and one Kast build. The [experiment](experiments/answer-truth/compiler-oracle.md) records the scope, method and results.

## Check it on your code

Add a function's name to a comment, then add a real call. Run `kast find NAME` after each change.
The comment shows up as a text match. Only the call adds a use.
[Check it yourself](https://kast.michne.com/#check-it-yourself) gives two more tests: plant a use across a module boundary, and leave one call out of a diff.

## Get started

You need an Apple silicon Mac or a Linux x86-64 machine and a Gradle project with Kotlin or Java sources.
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

2. If you use a coding agent, choose Claude Code, Codex, GitHub Copilot or Pi during installation. If you skipped that step, run the following command.

   ```shell
   kast agent install
   ```

   Start a new session and [verify the connection](https://kast.michne.com/agents#verify-the-connection). If you use only the terminal, go straight to step 3.

3. From a project root whose build code you trust, look up a function with a caller you know. Replace `submitOrder` with the function’s name.

   ```shell
   kast find submitOrder
   ```

   The first query grants trust to that exact root and runs Gradle with your permissions. Import and indexing can take several minutes. Check that the caller you expected appears under the right declaration.

[Set up Kast](https://kast.michne.com/#set-up) explains each step.
Queries use the installed runtime without contacting release servers. Your Gradle build can still need network access.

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
