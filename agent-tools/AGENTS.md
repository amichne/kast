---
type: Engineering Guide
title: "Kast agent integration"
description: "Defines the bundled skill and session hook."
resource: "repo://agent-tools"
tags: [kast, agents, plugins]
timestamp: "2026-12-14T17:40:00Z"
source_revision: 42e24b97ec9182e4a5f78b40ea5428a2b5ae44d4
code_sources:
  - path: agent-tools/hooks.json
  - path: agent-tools/hooks/hooks.json
  - path: agent-tools/package.json
  - path: agent-tools/pi/session-start.ts
  - path: agent-tools/skills/kast/SKILL.md
  - path: agent-tools/skills/kast/public-cli.md
  - path: agent-tools/skills/kast/recipes.md
  - path: build-logic/src/main/kotlin/support/tasks/control/GenerateAgentToolsTask.kt
  - path: .github/scripts/ci/checkout_skill.py
  - path: .github/scripts/ci/host_model.py
  - path: packaging/internal/query/generate-public-query.py
  - path: packaging/internal/recipe/generate_recipe_rejections.py
  - path: packaging/internal/recipe/recipe-rejections.schema.json
x-slopsentral-claims: |
  claim pi-extension "The Pi manifest loads `./pi/session-start.ts` and discovers skills under `./skills`."
    in agent-tools/AGENTS.md#scope
    pins key agent-tools/package.json#/pi
---

# Agent integration

## Scope

Change shipped skills and host integrations here. For publication settings, see [the local catalog](../.agents/AGENTS.md).

The Pi manifest loads `./pi/session-start.ts` and discovers skills under `./skills`.

`packaging/internal/query/generate-public-query.py` owns `references/query-schema.json` and `references/query-examples.json`.
The same generator owns `references/query-topics.md` and its named topic files.
Change the authored public schema before regeneration.
`packaging/internal/recipe/recipe-rejections.schema.json` defines each `recipe_rejected` document that `kast-recipe` prints.
`packaging/internal/recipe/generate_recipe_rejections.py` owns `skills/kast/scripts/recipe-rejections.sh` from that schema.
`kast-recipe` sources that file and calls its `refuse FAILURE [VALUE...]`. Do not print a rejection in the recipe by hand.
To add or change a rejection, change the schema, then run `mise run generated --write recipe-rejections`.
Ship `skills/kast/SKILL.md` inside the one composition.
The default skill links only to resources within its own directory.
Do not publish a separate skill archive.

`skills/kast/SKILL.md` stays short because agents keep it in context: it teaches `find` and routes to the rest.
`skills/kast/recipes.md` owns the find options, the other recipes, selection, working sets, Host settings, failures, and pitfalls.
`skills/kast/public-cli.md` owns authored guidance for public shell reads.
The bundled `skills/kast/SKILL.md` links to both.
Edit that guide directly. Keep query references under their existing generator owner.
The `checkout-skill` generated artifact copies `skills/kast` byte for byte to `.agents/skills/kast` and `.claude/skills/kast` for agents in this checkout.
These copies have no product version in its front matter. After a skill change, run `mise run generated --write checkout-skill` and commit both trees.

`hooks/hooks.json` calls `kast --internal-entrypoint=query hook session-start` for session context.
The native query executable owns event admission, project selection, and the trust check. Hooks do not grant trust.
For a root that an earlier query trusted, directly or through its worktree's checkout, the hook starts preparation in a detached process and returns.
Keep workspace decisions and IDE effects outside the harness adapters.
`--host agent` selects the one session-start envelope that Claude Code and Codex read. Outside a Gradle project its reply is empty.
When the session starts one level above Gradle projects, the reply names them. It prepares a single project, and never several.
`--host plain` prints only `additionalContext`, for GitHub Copilot and Pi. The same empty reply applies.
`hooks.json` owns the Copilot hook. Copilot prefers it to `hooks/hooks.json`.
`package.json` owns the Pi package, and `pi/session-start.ts` runs the same passive command. Pi has no hook configuration.
The default Codex manifest selects the canonical CLI skill and session hook.
The generator derives the Claude Code manifest and marketplace from that manifest. Do not author a second identity.
Claude Code finds `skills/` and `hooks/hooks.json` at their default paths.
The generator writes one composition. It contains no MCP server registration.
It copies this whole directory into the plugin, at most 128 paths and one MiB, so each file here ships to users.
Codex reads every registered marketplace before it lists plugins. The generator therefore writes a second catalog for the old `compositions/mcp` path, with installation `NOT_AVAILABLE`. An empty catalog would hide `kast@kast` from `kast agent refresh`.
Each agent owns its plugin configuration and cached resources.

After a change here or in the local catalog, run `mise run ci:host-model`.
CI fails when [xchg cannot model this tree](../.github/scripts/ci/AGENTS.md#keep-the-agent-tools-in-the-host-model), such as a skill with two invocation policies, or when it reports a new finding.
It also fails when xchg does not read `agent-tools` as the only local plugin `kast`. After you add, move or rename a plugin, update `TREES` in `host_model.py`.

Run `mise exec -- uv run --locked --project packaging pytest packaging/tests/test-agent-onboarding.py` for skill wording and hook command cases.
Run `mise exec -- uv run --locked --project packaging pytest packaging/tests/test-public-query-generation.py` for schema parity.
Run `mise exec -- uv run --locked --project packaging pytest packaging/tests/test-recipe-rejections.py` for each rejection's encoded shape and escaping.
Run `mise run gradle -p build-logic :test --tests '*GenerateAgentToolsTaskTest'` for the composition.
Run `mise run gradle :distribution:cli:test --tests '*SkillExportTest'` for skill export.
Run `mise run gradle :cli:test --tests '*PublicSkillCommandDriftTest'` for the commands that the skill teaches.
These tests do not prove model behavior or live host delivery.
