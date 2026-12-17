# Public documentation policy

Kast has one Mintlify site of four pages. `docs/public/docs.json` owns navigation and redirects.

| Page | Route | Reader action |
| --- | --- | --- |
| `index.mdx` | `/` | See what complete answers make possible, check them on your own code, decide whether Kast fits, and set it up. |
| `use.mdx` | `/use` | Ask a question, run its command, and read what the answer proves. |
| `callbacks.mdx` | `/callbacks` | Read caller attribution for calls inside lambdas, recover a callback rejection, and write and check a declared effect set. |
| `reference.mdx` | `/reference` | Look up a command, agent setup, setting, exit status, or recovery step. |

Keep the site at these four pages. Add a section to the page whose reader action it serves before you add a page.
Every earlier route redirects to one of the four pages. Keep those redirects so that published links still land.

## Source authority

Check each command and claim against its owner before you change a page:

- `install.sh` and `packaging/` own installation.
- `agent-tools/skills/kast/` owns the agent commands, such as `kast find` and `kast callers`, and `kast recipe`. The pages follow the skill's wording and limits.
- `kast COMMAND --help` and `kast describe` own command forms. The Go Control executable in `control-go/` owns `kast agent`.
- `kotlin/protocol/registry` owns the MCP tool names and descriptions.
- `kotlin/apps/management` owns workspace seeding: the snapshot for each repository, the order of seed sources, and the Gradle model that a new worktree receives.
- `agent-tools/skills/kast/public-cli.md` owns caller attribution, callback recovery, and declared effect set authoring. `kotlin/protocol/contract` owns the effect set documents, attribution kinds, and `declared-effects check` outcomes. `PublicSkillCommandDriftTest` compares the effect set example in `callbacks.mdx` with the skill.

The pages describe current behavior only. Do not add a claim that the source or an installed command cannot show.
Past review reports under `docs/reviews` keep their recorded source version.

## Glossary ownership

[The glossary](../GLOSSARY.md) defines the terms for current docs and agent guides. `docs/glossary.json` owns its definitions and document scope. `GLOSSARY.md` is generated from it.

Each entry defines a term and gives an example. It states what makes the concept distinct. It cites source proof. Use that term for that concept. Keep code names, commands, and attributed quotes.

The glossary governs terms within its declared scope. Past review reports keep their recorded terms. It still needs an independent reader review.

Use these terms as repository policy. `PROVISIONAL` means the independent reader review is still absent.

An accepted spelling does not define a concept. Related concepts are not always synonyms. Reject a form only with proof that it names the same thing.

Kast owns the JSON parser, renderer, and schema in `docs/internal/tooling`.

From the repository root, regenerate the reader view:

```shell
mise run generated --write glossary
```

`verifyDocumentationGlossary` runs through `check` and `productBuildGate`. It rejects a stale view and rejected forms in current prose.

The parser rejects unknown variants and clashing labels. It rejects missing evidence and invalid concept links. It keeps `REVIEW` forms without replacing them.

## Acceptance procedure

1. Make sure that navigation reaches each page and every redirect lands on one of the four pages.
2. Run `mise run docs:all`. It runs the parser, glossary, and installer-example checks, then `mint validate` and `mint broken-links`.
3. Read each changed page without conversation context and identify its prerequisites, next action, and completion evidence.

A docs build does not prove that readers understand the page or that a command behaves as described.

The live site reads `docs/public` from `main`. Get separate approval to publish. After it is live, check the four pages and a sample of redirects.
