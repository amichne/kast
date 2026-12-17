# Kast

[![Ask DeepWiki](https://deepwiki.com/badge.svg)](https://deepwiki.com/amichne/kast)

**Compiler understanding for your coding agent.**

Kast gives your coding agent a private IntelliJ analysis runtime for the Kotlin and Java code in your Gradle project.
The agent gets resolved declarations, callers, and IDEA diagnostics instead of text matches.
Each answer says whether the search finished, so the agent can tell "none found" from "not fully searched".

## Get started

You need:

- An Apple silicon Mac or a Linux x86-64 machine, and a Gradle project with Kotlin or Java sources.
- A coding agent, such as Claude Code or Codex.

Kast supplies its runtime. You do not need desktop IDEA, Python, or uv.

Setup takes three steps.

1. Install Kast from any directory.

   ```shell
   /bin/bash -c "$(curl -fsSL https://raw.githubusercontent.com/amichne/kast/main/install.sh)"
   ```

   The installer selects one complete build. Step 2 connects your agent.
   If your shell cannot find `kast`, add the directory that the installer prints to your `PATH`, then open a new terminal.

2. Connect your agent. The installation includes one plugin for Claude Code, Codex, GitHub Copilot, and Pi, with the Kast skill, session hook, and MCP server:

   ```shell
   kast agent install
   ```

   The command lists the agents it finds, and you select them. [Agent setup](https://kast.michne.com/reference#agent-setup) gives the steps for other agents.
   Start a new agent session in your project. Agent setup does not start the runtime or grant trust.

3. Query from a project root whose build code you trust. The first explicit semantic request grants trust to that exact root and starts its private Host. Replace `submitOrder` with a class or function in your project.

   ```shell
   kast find submitOrder
   ```

   Look for `complete` and that declaration's file and line span. A first query can take several minutes for Gradle import and indexing.

[Set up Kast](https://kast.michne.com/#set-up) explains each step.
Queries use installed runtime bytes without contacting release servers. Your Gradle build can still need network access.

## Learn more

- [Use Kast](https://kast.michne.com/use): the questions you can ask and what each answer proves
- [Callbacks and packs](https://kast.michne.com/callbacks): who runs a call inside a lambda, and how to declare it
- [Reference](https://kast.michne.com/reference): commands, settings, and troubleshooting
- [Contribute to Kast](docs/development.md)

Kast uses the [GNU General Public License v3.0 only](LICENSE).
Report security issues through [private vulnerability reporting](https://github.com/amichne/kast/security/advisories/new).

## Repository entrypoints

Use `install.sh` for installation and [the public documentation](docs/public/index.mdx) for product guidance.
Contributors can discover public files with `bin/kast-repo list` and read them with `bin/kast-repo read <path>`.
Explicit `--internal` expansion includes private implementation.
The [engineering guide](AGENTS.md) routes source work and explains its evidence limits.
