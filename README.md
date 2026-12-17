# Kast

[![Ask DeepWiki](https://deepwiki.com/badge.svg)](https://deepwiki.com/amichne/kast)

**Ask your Kotlin and Java code questions that search cannot answer, and get answers you can check.**

Kast runs IntelliJ IDEA's analysis of your Gradle project, with no IDE window, for your coding agent and your terminal.
Each answer is a set that the compiler resolves, and each answer says if that set is complete.
Complete sets combine: you can subtract, intersect, and join them, and the result is exact too.

![Nine public functions in orders, minus six functions that tests call, gives three public functions that no test calls. Each set is complete.](docs/public/images/value/set-algebra.svg)

## Questions you can now ask

- **Which public functions does no test call?** Subtract one exact set from another.
- **Does any code in `app/` still use `legacy/`?** A complete, empty answer is a proof, not a failed search.
- **What uses the code that my diff changed, outside the diff?** `kast affected --base main` lists each one, as a file and line.
- **Where does this value go?** Kast follows it through returns, arguments, and property reads, and names where it stops.
- **Which code runs this lambda?** That is often not the function that contains it.

When Kast cannot prove an answer complete, the answer says so and names the reason. It does not guess.
[See each question answered](https://kast.michne.com/), with a picture and a command.

## Measured, with a method you can run

On 673 declarations in [http4k](https://github.com/http4k/http4k) `core/core`, compared with the uses that the Kotlin compiler itself reports:

- Kast gave 659 complete answers, and 0 were wrong. The other 14 said that they were not complete, and why.
- Whole-word text search found the exact set of uses for 227 of the 673.

The [answer-truth suite](experiments/answer-truth/README.md) records the build, the cases, and the commands to run it again.

## Check it on your code

Add a function's name to a comment, then add a real call. Run `kast find NAME` after each change.
The comment shows up as a text match. Only the call adds a use.
[Check it yourself](https://kast.michne.com/#check-it-yourself) gives two more tests: plant a use across a module boundary, and leave one call out of a diff.

## Get started

You need an Apple silicon Mac or a Linux x86-64 machine, a Gradle project with Kotlin or Java sources, and a coding agent such as Claude Code or Codex.
Kast supplies its runtime. You do not need desktop IDEA, Python, or uv.

1. Install Kast:

   ```shell
   /bin/bash -c "$(curl -fsSL https://raw.githubusercontent.com/amichne/kast/main/install.sh)"
   ```

   If your shell cannot find `kast`, add the directory that the installer prints to your `PATH`, then open a new terminal.

2. Connect your agent. The plugin for Claude Code, Codex, GitHub Copilot, and Pi holds the Kast skill, a session hook, and the MCP server:

   ```shell
   kast agent install
   ```

   Then start a new agent session in your project. [Agent setup](https://kast.michne.com/reference#agent-setup) covers other agents.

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

- [Overview](https://kast.michne.com/): what each kind of answer makes possible
- [Use Kast](https://kast.michne.com/use): the questions you can ask and what each answer proves
- [Callbacks and declared effects](https://kast.michne.com/callbacks): who runs a call inside a lambda, and how to declare it
- [Reference](https://kast.michne.com/reference): commands, settings, and troubleshooting
- [Contribute to Kast](docs/development.md)

Kast uses the [GNU General Public License v3.0 only](LICENSE).
Report security issues through [private vulnerability reporting](https://github.com/amichne/kast/security/advisories/new).

## Repository entrypoints

Use `install.sh` for installation and [the public documentation](docs/public/index.mdx) for product guidance.
Contributors can discover public files with `bin/kast-repo list` and read them with `bin/kast-repo read <path>`.
Explicit `--internal` expansion includes private implementation.
The [engineering guide](AGENTS.md) routes source work and explains its evidence limits.
