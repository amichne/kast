# Kast

[![Ask DeepWiki](https://img.shields.io/badge/Ask-DeepWiki-2454C6)](https://deepwiki.com/amichne/kast)

**Let your coding agent ask IntelliJ IDEA.**

When you work on Kotlin in IntelliJ IDEA, you don’t stop at a text search. You jump to the implementation, find the usages and see who calls a function, then decide what to do. Your coding agent usually has only the text search, so you end up doing the lookups for it.

With Kast, your agent can look up Kotlin and Java code itself. It works with Claude Code, Codex, GitHub Copilot and Pi. You don’t need to keep the IDE open.

[Get started](#get-started) · [Read the docs](https://kast.michne.com)

## What can I ask?

Ask in your own words, whatever you’re working on.

- **Finding your way around.** [What happens after someone submits an order?](https://kast.michne.com/callers#follow-outgoing-calls-or-inspect-uses)
- **Tracing data.** [Where does the customer’s email address go?](https://kast.michne.com/value-flow)
- **Chasing a bug.** [Which code runs this callback?](https://kast.michne.com/lambda-callers)
- **Planning a change.** [What else has to change if `charge` takes another argument?](https://kast.michne.com/review-changes#look-ahead-before-editing)
- **Removing a dependency.** [What in `app` still uses `legacy`?](https://kast.michne.com/module-boundaries)
- **Writing tests.** [Which public functions do our tests never call directly?](https://kast.michne.com/test-calls)
- **Getting ready to merge.** [What still depends on the code my branch changed?](https://kast.michne.com/review-changes)

Take the customer’s email address. Its name changes as it moves between functions, so a search for `customer` loses it. Kast follows the value and shows where the trail ends.

![The value returned by loadCustomer passes through render. Its email address reaches Transport.send, an external call.](docs/public/images/value/value-flow.svg)

Your agent reads the code Kast points to and explains what it means. You decide what to change. If Kast can’t account for part of the code it searched, [the answer says so](https://kast.michne.com/answers).

## Get started

You need an Apple silicon Mac or a Linux x86-64 machine and a Gradle project with Kotlin or Java sources.
Kast supplies its runtime. You do not need desktop IDEA, Python, or uv.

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

3. Start a new agent session in a project whose build code you trust. Ask about a function with a caller you know, and leave the caller out of the prompt.

   > Use Kast to find every use of `submitOrder`, including tests. Show me the files and lines, and tell me if the list is complete.

   Kast doesn’t show a separate trust prompt. The first query, including one from your agent, trusts that exact project root and runs Gradle with your permissions. Import and indexing can take several minutes. [Check that the answer includes your caller](https://kast.michne.com/agents#verify-the-connection).

   To try Kast without an agent, run `kast find submitOrder` from the project root.

[Set up Kast](https://kast.michne.com/#set-up) explains each step.
Queries use the installed runtime without contacting release servers. Your Gradle build can still need network access.

## Limits

Kast analyzes code without running it. Calls that only exist at run time, such as those made through reflection or dependency injection, are outside every answer.
It reads Gradle projects, not Maven projects.

Java support is narrower than Kotlin support. Kast finds uses of Java declarations, including Kotlin property reads of Java getters.
It cannot select a Java field yet, it does not list the calls inside a Java method, and it checks diagnostics and makes edits in Kotlin files only.

## How accurate is it?

We compared the call sites found by Kast and whole-word search with those the Kotlin compiler reported for 673 declarations in [http4k](https://github.com/http4k/http4k) `core/core`. We excluded imports and callable references.

- Kast 0.0.5825 returned the exact set of call sites for 671 declarations. It couldn’t give a complete answer for the other two.
- Whole-word search returned the exact set for 227 declarations.

These results cover one module and one Kast build. The [experiment](experiments/answer-truth/compiler-oracle.md) records the scope, method and results. A separate experiment covers [what an agent catches in review](experiments/answer-truth/README.md).

To test Kast on your own code, [plant a change and ask your agent to find it](https://kast.michne.com/#check-it-yourself).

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
