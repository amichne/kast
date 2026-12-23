# Kast agent guidance

This directory owns the canonical Kast skill for the native `kast` command.
The build projects it into one plugin for Claude Code, Codex, GitHub Copilot, and Pi, with the session hook.
Kast writes no agent configuration. Each agent installs the plugin with its own commands.

## Export the skill

```sh
kast install skill
kast install skill --output ./guidance
```

The output directory is the parent of `kast/`.
The default parent is `./.agents/skills`.
A complete identical skill returns `ALREADY_INSTALLED` without writes.
A different or incomplete skill returns `SKILL_EXISTS` and keeps every byte.
Select another output directory or explicitly remove the old skill before another export.
Each exported skill records the Control version in `metadata.version`.

## Connect an agent

An installation holds one marketplace, `share/kast/agent-tools`, with the plugin `kast@kast`: the skill and the session hook.

`.codex-plugin/plugin.json` is the one authored identity. The generator derives the Claude Code manifest, the marketplace, and the Pi package version from it.
GitHub Copilot reads the Claude Code marketplace.

```sh
kast agent install
kast agent install codex pi
kast agent refresh
kast agent remove codex
```

These commands run each agent's own plugin commands. An install or refresh also removes the MCP server entry and the `compositions/mcp` source that an earlier Kast registered.

Codex reads every registered marketplace before it lists installed plugins.
Control keeps one catalog at the old `compositions/mcp` path so that refresh can find `kast@kast` and move it to the current marketplace.
That catalog marks installation as `NOT_AVAILABLE`. The old path contains no plugin or MCP server.

Start a fresh agent session. A completed plugin installation does not establish content in an existing agent session.
Codex runs the session hook only after the user trusts it. Copilot runs it only in a trusted folder.
The [agent setup guide](../docs/public/agents.mdx) gives the complete procedure.

## Workspace preparation

The first explicit semantic request trusts the exact canonical workspace root and prepares its private IntelliJ IDEA Host.
The CLI uses that managed runtime. Use a workspace whose build code you trust.

Wait explicitly when a task needs a ready workspace:

```sh
kast workspace wait --workspace /absolute/project/path --wait 30000
kast workspace wait --workspace /absolute/project/path --wait indefinite
```

The first command permits 30000 milliseconds. The second has no preparation deadline.
Both report their wait mode before preparation. Cancellation, native failure, a changed host, and editor closure end the wait.
A preparation timeout returns exit status 124. It does not prove that native import work stopped.
Inspect current workspace state before repeating an uncertain lifecycle effect.

Set `KAST_WORKSPACE_PREPARATION_WAIT` to positive milliseconds or `indefinite` for the default allowance.
Each wait keeps its own allowance when it joins existing preparation.
The setting also supports saved installation and workspace configuration. Explicit `--wait` takes precedence.
Without a setting or flag, the existing 1020000-millisecond allowance applies.

Follow-up source reads, retained-result reads, and queries from issued references use the existing workspace.
They preserve the original authority and reject stale references without causing a model reload.
Use `kast diagnostic check --path src/main/kotlin --json` to inspect compiler diagnostics.
Use `--path .` explicitly for the workspace root. Incomplete coverage does not establish a clean scope.
Set `KAST_DEBUG=1` to send preparation and response diagnostics to stderr.
Normal commands keep these diagnostics silent. Library logs report errors only.

`kast status` reports the running coordinator's version, or `COORDINATOR_NOT_RUNNING`.
`NOT_OBSERVED_BY_COORDINATOR` marks Codex facts that the running coordinator does not observe. Neither reason establishes workspace readiness.

## Contract and recovery

Use `kast describe` for the installed CLI contract.
The [canonical skill](skills/kast/SKILL.md) owns scope, the default `find` lookup, and claim strength.
Its [recipes](skills/kast/recipes.md) own issued references, qualifications, cancellation, and recovery guidance.
The [public CLI guide](skills/kast/public-cli.md) supplies shell examples.

## Development evidence

Run `./gradlew -p build-logic :test --tests '*GenerateAgentToolsTaskTest'` for composition and resource admission.
Run `./gradlew :distribution:cli:test --tests '*SkillExportTest'` for skill export.
Run `./gradlew :cli:test --tests '*PublicSkillCommandDriftTest'` to check the commands that the skill teaches.
These tests do not establish a live semantic query or model behavior.
