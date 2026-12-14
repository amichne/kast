# Product brief

## Description

Kast extends coding agents working on Kotlin Gradle projects with IntelliJ IDEA's compiler analysis.
The product shift is from inferring code meaning from text to working with compiler-resolved declarations and uses.
Users describe their work naturally. The agent runs Kast's commands.
The native `kast` command is the primary interface, and `kast find` is the default lookup.

## Primary audience

Kotlin developers who already work with a coding agent.
The setup path supports a first installation without a checkout or an existing Kast CLI.

## Navigation and ownership

The site has four pages:

- `index.mdx`: what Kast does, installation, agent connection, and the first query.
- `use.mdx`: the questions you can ask, the command behind each, and what each answer proves.
- `callbacks.mdx`: who runs a call inside a lambda, callback recovery, and callback effect packs.
- `reference.mdx`: commands, agent setup, settings, exit statuses, and troubleshooting.

Keep the site at four pages. Every earlier route redirects to one of them.
`install.sh` owns installation. The Kast skill in `agent-tools/skills/kast` owns query wording and limits.

## Claims and limits

The product standard is never silently wrong: establish the fact with evidence or expose the gap.
A complete answer proves its scope; an answer that is not complete does not prove absence.
Source relationships do not prove runtime execution.
Do not invent successful transcripts or treat example output as a measured result.
