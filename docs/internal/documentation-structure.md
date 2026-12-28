# Public documentation policy

Give each major question one page. Put the reader’s question in the title and a short task label in the sidebar. The overview is the exception: its title says what Kast is for. Keep flags, variants and exceptions with the question they answer.

The [site configuration](../public/docs.json) owns navigation and redirects. Keep published routes and section bookmarks working when a guide moves. Link directly to the new guide from current pages.

## Introduce Kast

Start the README and the overview with work the reader already does. They follow callers, implementations and usages in IntelliJ IDEA, while their agent searches text.

- Say what Kast is in one or two sentences, then what makes it different.
- Support each difference with an example the reader can check: Kast follows declarations instead of words, reports whether a list is complete and lets one answer start the next question.
- Say when text search is the better tool.
- Put the concepts behind the answers in [How Kast works](../public/how-it-works.mdx), not in the introduction.
- Name several activities before setup. Include understanding code, investigating a bug, planning a change, testing and review.
- Do not let one activity, such as code review, become the introduction. Put its detail in its guide.
- Keep measurements in the guide for the task they measured. After setup, give the headline result with its scope and link to the guide.
- Separate what Kast establishes, what the agent infers and what the reader decides.

## Choose a page

Keep the starting pages, CLI reference and troubleshooting one click away. Under **Guides**, use one level of nested groups. Mintlify keeps top-level groups open. Set `expanded: false` on each nested group and `interaction.drilldown: false` so readers can inspect a topic without leaving the current page.

| Sidebar | Route | Reader action |
| --- | --- | --- |
| Get started | [`/`](../public/index.mdx) | See what a connected agent can look up during everyday work, set up Kast and verify the first answer. |
| | [`/agents`](../public/agents.mdx) | Connect an agent and verify its plugin and hook. |
| | [`/use`](../public/use.mdx) | Choose a question to ask while understanding, changing or testing code. |
| | [`/how-it-works`](../public/how-it-works.mdx) | Understand declarations, relationships, completeness and the Host. Compare Kast with IntelliJ IDEA actions. |
| | [`/answers`](../public/answers.mdx) | Decide what a completeness summary proves in the requested scope. |
| Guides → Understand code | [`/find-uses`](../public/find-uses.mdx) | Locate a declaration, distinguish uses from text matches and select an overload. |
| | [`/callers`](../public/callers.mdx) | Follow incoming and outgoing calls. |
| | [`/implementations`](../public/implementations.mdx) | Find overrides and uses through an interface. |
| | [`/value-flow`](../public/value-flow.mdx) | Follow a value from one call and report where the path stops. |
| | [`/lambda-callers`](../public/lambda-callers.mdx) | Identify who invokes a lambda and recover evidence after a rejection. |
| Guides → Change code | [`/module-boundaries`](../public/module-boundaries.mdx) | Check whether one module still references another. |
| | [`/forbid-calls`](../public/forbid-calls.mdx) | Forbid direct calls of one function with a committed rule. |
| | [`/edits`](../public/edits.mdx) | Choose and verify a controlled edit with `kast edit`. |
| | [`/diagnostics`](../public/diagnostics.mdx) | Check Kotlin compiler diagnostics and coverage. |
| | [`/test-calls`](../public/test-calls.mdx) | Find public functions with no direct test calls. |
| | [`/review-changes`](../public/review-changes.mdx) | Review uses outside a diff. |
| Guides → Build queries | [`/queries`](../public/queries.mdx) | Select fields, combine stages and read retained results. |
| | [`/shared-callers`](../public/shared-callers.mdx) | Intersect two caller sets. |
| | [`/callbacks`](../public/callbacks.mdx) | Write and check a declared effect set. |
| Guides → Manage Kast | [`/updates`](../public/updates.mdx) | Upgrade, repair, stop or remove Kast. |
| | [`/workspace-settings`](../public/workspace-settings.mdx) | Inspect and change settings for a project root. |
| | [`/reuse-index`](../public/reuse-index.mdx) | Transfer a compatible index and optionally a Gradle model. |
| Reference and help | [`/reference`](../public/reference.mdx) | Look up commands, options and exit statuses. |
| | [`/stability`](../public/stability.mdx) | Check the 1.x compatibility policy and how Kast announces a break. |
| | [`/migration`](../public/migration.mdx) | Update scripts and settings from stable 0.55.2 or a preview. |
| | [`/fix-errors`](../public/fix-errors.mdx) | Diagnose setup, workspace and query failures. |

## Source authority

Check each command and claim against its owner before you change a page.

- `install.sh` and `packaging/` own installation.
- `agent-tools/skills/kast/` owns the agent commands, such as `kast find` and `kast callers`, and `kast recipe`. The pages follow the skill's wording and limits.
- `kast COMMAND --help` and `kast describe` own command forms. The Go Control executable in `control-go/` owns `kast agent`.
- `kotlin/protocol/registry` owns the public tool descriptions that `kast describe` and `kast edit --help` print.
- `kotlin/apps/management` owns the snapshot for each repository, the order of seed sources and the Gradle model that a new worktree receives.
- `agent-tools/skills/kast/public-cli.md` owns caller attribution, callback recovery, and declared effect set authoring. `kotlin/protocol/contract` owns the effect set documents, attribution kinds, and `declared-effects check` outcomes. `PublicSkillCommandDriftTest` compares the effect set example in `callbacks.mdx` with the skill.

The pages describe current behavior only. Do not add a claim that the source or an installed command cannot show.
Do not keep plans, reviews or evidence of past work, and do not add an archive. Delete a document when its work ends or its subject leaves the product. Git history is the record.

## Glossary ownership

[The glossary](../GLOSSARY.md) defines the terms for current docs and agent guides. `docs/glossary.json` owns its definitions and document scope. `GLOSSARY.md` is generated from it.

Each entry defines a term and gives an example. It states what makes the concept distinct. It cites source proof. Use that term for that concept. Keep code names, commands, and attributed quotes.

The glossary governs terms within its declared scope. It still needs an independent reader review.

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

1. Add the MDX file to one sidebar group. Link each task from the matching section of the question guide. Check old routes and fragments against their current destinations.
2. Review product consumers before adding a page to `DOCUMENTATION_PATHS` in [the CI selector](../../.github/scripts/ci/validation_scope.py). Run `mise run fast` to check navigation, redirects and CI selection.
3. Run `mise run docs:all`. It runs the parser, glossary and installer-example checks, then `mint validate` and `mint broken-links`.
4. Read each changed page without conversation context and identify its prerequisites, next action and completion evidence.
5. In the desktop sidebar and mobile menu, expand a topic without leaving the page. Open a guide and verify that its topic and page are easy to find again.

A docs build does not prove that readers understand the page or that a command behaves as described.

The live site reads `docs/public` from `main`. Get separate approval to publish. After it is live, check the changed pages, their sidebar entries and a sample of redirects.
