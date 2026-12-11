# Repository knowledge

Kast publishes its own plugin through [the local catalog](plugins/marketplace.json).
For guide maintenance use [Slopsentral](https://github.com/amichne/slopsentral) and its
[`repository-knowledge` plugin](https://github.com/amichne/slopsentral/tree/main/.agents/plugins/repository-knowledge).
The `code-knowledge-base` skill supplies the ledger command and its locked dependencies.
Keep plugin checkouts and runtime caches outside Kast.

## Ledger workflow

Run from the Kast root. Set `SLOPSENTRAL` to a local checkout of Slopsentral.
The examples use the Codex plugin layout reviewed at [4.0.46](https://github.com/amichne/slopsentral/tree/9d5fcfa449e17630ec5784aa7026cdcdcb8da69d/.agents/plugins/repository-knowledge).
Use the installed skill directory instead if your runtime supplies it.

```sh
skill="$SLOPSENTRAL/.agents/plugins/repository-knowledge/skills/code-knowledge-base"
ledger() { uv run --locked --script "$skill/scripts/knowledge_ledger.py" --repo . "$@"; }
ledger impact settings.gradle.kts
ledger check
```

1. Run `impact` with the paths you intend to change. Read the owning sentences and every passage that cites them.
2. When declaring a fact, write one sentence in the narrowest guide. Copy it verbatim into the adjacent ledger with a stable ID and the host section slug.
   Prefer a symbol or configuration key. Pin a short line range when the language lacks a structural anchor. Use `requires` for existence alone.
3. Cite the ledger from other sections with an ordinary Markdown link such as [the fixture switch](../AGENTS.claims#fixture-selection).
   Keep direct evidence links out of that passage.
4. Run `ledger check`. Restore detached text or references, repair broken anchors, and use `ledger why ID` to trace suspect dependencies.
   For a new or stale claim, reread its evidence, host and mentions together. Correct the prose before running `ledger confirm ID`.
   Only this command writes `knowledge.lock`. Review its diff. Retire an obsolete fact with `ledger retract ID` and remove its text and citations together.
5. Rerun `ledger check` and `mise run prose`. Check new files with `git status --short`.
   A valid claim matches the reviewed evidence version. The reviewer still has to establish that the sentence follows from the source.
