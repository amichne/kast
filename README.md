# Kast

[![Ask DeepWiki](https://img.shields.io/badge/Ask-DeepWiki-2454C6)](https://deepwiki.com/amichne/kast)

**Let your coding agent look up code the way you do.**

Kast is a command-line tool that gives coding agents IntelliJ IDEA’s analysis of your Kotlin and Java code. Your agent runs it like a search. It gets back what you’d expect from an IDE: the callers, implementations and uses of the code you mean, by file and line.

You rely on those answers whenever you read, debug or change Kotlin. If your agent works from text search, you end up filling in what the search can’t see. Kast gives it the answers directly. You don’t need to keep the IDE open.

[Get started](#get-started) · [Read the docs](https://kast.michne.com) · [How Kast works](https://kast.michne.com/how-it-works)

## What makes Kast different?

**It finds uses that don’t contain the name.** In Kotlin, `order.total` can call a Java method named `getTotal()`. Text search misses that line and returns a comment, a string and another class’s getter.

![Six lines of code. Text search for getTotal misses the Kotlin property order.total and matches a comment, a string and a different getter. Three lines use Order.getTotal.](docs/public/images/value/exact-vs-guess.svg)

**It says when the list is complete.** An empty text search can’t tell you that nothing uses a function. Kast [says whether it accounted for all the code you asked about](https://kast.michne.com/answers), and marks the answer incomplete when it couldn’t.

**It can build on an earlier answer.** Your agent can take the public functions in a module, remove the ones tests call and ask who calls the rest. If a list is incomplete, Kast refuses to subtract it.

## What is Kast good at?

- **Understanding code.** [What happens after someone submits an order?](https://kast.michne.com/callers#follow-outgoing-calls-or-inspect-uses) [Where does the customer’s email address go?](https://kast.michne.com/value-flow) [Which code runs this callback?](https://kast.michne.com/lambda-callers)
- **Changing code.** [What else has to change if `charge` takes another argument?](https://kast.michne.com/review-changes#look-ahead-before-editing) [What in `app` still uses `legacy`?](https://kast.michne.com/module-boundaries)
- **Testing and reviewing.** [Which public functions do our tests never call directly?](https://kast.michne.com/test-calls) [What still depends on the code my branch changed?](https://kast.michne.com/review-changes)

As a rule of thumb, use Kast when the question is who, which or whether that’s all of them. Use text search for strings, comments and configuration files.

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

   The first query, including one from your agent, grants trust to that exact root and runs Gradle with your permissions. Import and indexing can take several minutes. [Check that the answer includes your caller](https://kast.michne.com/agents#verify-the-connection).

   To try Kast without an agent, run `kast find submitOrder` from the project root.

[Set up Kast](https://kast.michne.com/#set-up) explains each step.
Queries use the installed runtime without contacting release servers. Your Gradle build can still need network access.

## Limits

Kast analyzes code without running it. Calls that only exist at run time, such as those made through reflection or dependency injection, are outside every answer.
It reads Gradle projects, not Maven projects.

Java support is narrower than Kotlin support. Kast finds uses of Java declarations, including enums, records, fields, and Kotlin property reads of Java getters.
It cannot select a Java annotation type, it does not list the calls inside a Java method, and it checks diagnostics and makes edits in Kotlin files only.

## How accurate is it?

We compared the call sites found by Kast and whole-word search with those the Kotlin compiler reported for <span data-result="uses.declarations">673</span> declarations in [http4k](https://github.com/http4k/http4k) `core/core`. We excluded imports and callable references. The Kast figures are for Kast <span data-result="uses.kast">1.0.2</span>.

- Kast returned the exact set of call sites for **<span data-result="uses.exact">673</span> declarations**.
- Whole-word search returned the exact set for <span data-result="uses.search_exact">234</span> declarations.

We also asked for callers, callees, implementations, overridden members, calls through an interface, absent names and module dependencies. Kast called <span data-result="lists.complete">2,107</span> of those lists complete.<span data-result-claim="lists.wrong = 0"> **None differed from the compiled code or the source text.**</span>

The experiments record the scope, method and results for [uses](experiments/answer-truth/compiler-oracle.md) and [the other lists](experiments/answer-truth/closure-oracle.md). A separate experiment covers [what an agent catches in review](experiments/answer-truth/README.md).

To test Kast on your own code, [plant a change and ask your agent to find it](https://kast.michne.com/#check-it-yourself).

## Learn more

- [Read an answer](https://kast.michne.com/answers) before reporting a complete list or an empty result.
- [Write and check a declared effect set](https://kast.michne.com/callbacks) for a verified callback.
- [Look up commands and exit codes](https://kast.michne.com/reference) or [troubleshoot a failure](https://kast.michne.com/fix-errors).
- [Contribute to Kast](docs/development.md)

Kast uses the [GNU General Public License v3.0 only](LICENSE).
IntelliJ IDEA and JetBrains are trademarks of [JetBrains s.r.o.](https://www.jetbrains.com) Kast is not affiliated with JetBrains, and JetBrains does not endorse it.
Report security issues through [private vulnerability reporting](https://github.com/amichne/kast/security/advisories/new).

## Repository entrypoints

Use Homebrew on a Mac or `install.sh` on Linux for installation, and [the public documentation](docs/public/index.mdx) for product guidance.
Contributors can discover public files with `bin/kast-repo list` and read them with `bin/kast-repo read <path>`.
Explicit `--internal` expansion includes private implementation.
The [engineering guide](AGENTS.md) routes source work and explains its evidence limits.
