# Kast glossary tool

This directory owns the local grammar and projections for `docs/glossary.json`.
It also projects tracked OpenWiki OKF into the public site.
It does not depend on a shared glossary service or installed plugin files.
The [documentation policy](../documentation-structure.md#glossary-ownership) defines its consumer commands.

## Inputs and outcomes

The parser checks the JSON schema first. It then creates fixed concept values.
It rejects duplicate keys, unknown fields, unknown variants, missing evidence, label collisions, invalid scopes, and unknown related concepts.
Source citations remain evidence references. The tool never fetches their URLs or proves their meaning.

The reader views come from the parsed glossary.
`--render` writes the internal reader view. `--public-render` writes the public MDX glossary.
Both views use the same canonical definitions and source links.
`--check-render` rejects a stale internal view. `--check-public-render` rejects a stale public view.
These checks do not change their input files.

Exit `0` means that the glossary and requested projections passed, without rejected forms in the supplied prose.
Exit `1` means that scoped prose contains a replacement target or review target.
Exit `2` means that an input, grammar, local effect, or projection failed.
The JSON report keeps the glossary digest. It also keeps file digests, findings, and their source locations.

CommonMark documents use `mdast-util-from-markdown` 2.0.2 with explicit YAML frontmatter extensions.
The fences start on the first line with `---` and end with `---` or `...`.
Each delimiter starts in column one and permits trailing spaces or tabs.
An incomplete delimiter pair remains Markdown. The adapter does not parse YAML values.
The adapter excludes code, frontmatter, and link destinations through native source ranges.
It matches raw glossary literals, with exact source positions for repeated text, escapes, and Unicode.
It does not match a term that needs entity decoding.
Opaque HTML keeps the earlier lexical policy, including visible text, attribute text, and prose after a comment terminator.
Image alternatives and reference definitions keep that same conservative policy.
Native code ranges protect literal comment markers before the lexical comment policy applies.
This opaque-markup policy does not claim rendering semantics.

MDX keeps the earlier lexical procedure. Plain text keeps literal scanning.
Neither path invokes the CommonMark parser.
CommonMark and MDX keep the earlier URL mask.
All paths apply the declared include and exclude patterns, with the longest label at overlapping locations.
Directory scans omit Git metadata, Gradle state, virtual environments, Python caches, build outputs, and Node dependencies before file selection.
These checks do not prove that source meaning is the same. They do not prove current source truth or that readers understand it.

The CLI sends all scoped CommonMark documents through one parser process.
The adapter checks each source identity and fixed range first. The glossary matcher then reads them.
It converts UTF-16 offsets to Python source positions and rejects offsets inside surrogate pairs.
The process can run for 30 seconds. A request can hold up to 8 MiB. A response can hold up to 32 MiB.
A batch admits at most 4,096 CommonMark documents. Each document admits at most 262,144 ranges.
Parser failures stop the scan with a finite `MARKDOWN_*` code. No lexical fallback replaces a failed parser.
`MARKDOWN_START` means that Node cannot start. `MARKDOWN_RUNTIME` means that its version differs from the declared runtime.
`MARKDOWN_INPUT` rejects the request contract. `MARKDOWN_LIMIT` rejects a size or count limit.
`MARKDOWN_PARSE` reports a parser failure. `MARKDOWN_NODE` rejects an unknown node type.
`MARKDOWN_RESPONSE` rejects the response contract or source identity.
`MARKDOWN_EXIT` reports a child exit without a response. `MARKDOWN_TIMEOUT` reports the process time limit.

## Development

Node 24.21.0 is a direct runtime dependency in the root `mise.toml`.
The parser uses the local `npm` lock. It does not import a global Mintlify installation or the Node dependency of Pyright.
The Gradle tasks install locked `npm` dependencies with package scripts off and isolated `npm` configuration.
CI pins the same Node version.

From the repository root, install the locked parser dependencies:

```shell
mise exec -- ./gradlew documentationMarkdownDependencies
```

From this directory, run:

```shell
mise exec -- npm run check --prefix markdown
mise exec -- uv run --locked pytest
mise exec -- uv run --locked pyright
mise exec -- uv run --locked ruff format --check .
mise exec -- uv run --locked ruff check .
```

The root `verifyDocumentationGlossary` task examines repository projections and current prose without the tooling tests.
Run `documentationToolingTest` to examine the tooling itself.
The root `check` and `productBuildGate` tasks include both tasks.
Both consumers use one locked Python environment under `build/documentation/python`.
Their reports reside in `build/reports/validation/`.
Gradle reuses unchanged reports and reruns consumers after an input change or a report deletion.

The shared prose assessor remains a separate consumer.
Slopsentral revision `110e904fd8cf70c27d1f6547e21320dc569a91ea` supplies its current schema-v1 procedure with `--glossary`.
Keep historical reports under `docs/reviews` unchanged at their recorded revision.

## Candidate evidence

`markdown/evidence-assess.ts` uses the locked native OpenWiki store, ignore policy, repository resolver, and preflight.
It distinguishes completed current, stale, and unresolved Claims from failed assessment.
Missing Claims, empty Claims, orphaned sidecars, and page-digest disagreement cannot establish currentness.
The command neither finalizes nor advances semantic verification.
The locked native runtime is OpenWiki `0.9.0`.
`verifyKnowledgeClaims` examines integrity and current evidence across the complete canonical corpus.
Its report separates `current`, `review-required`, and `unresolved` assessments from integrity acceptance.
Source drift requests maintenance without rewriting recorded Claims or granting publication authority.
Malformed identities, incoherent page attribution, and incomplete assessment execution remain blocking.

```shell
mise exec -- node docs/internal/tooling/markdown/evidence-assess.ts --root "$PWD" --scope public
mise exec -- node docs/internal/tooling/markdown/evidence-assess.ts --root "$PWD" --scope canonical
```

The update workflow uses the isolated maintenance coordinator and native completion checks.
It retains partial work and checkpoints as review artifacts.
Only a completely qualified candidate can produce an update pull request.

`reader_contracts.py` reads page contracts from `docs/okf-public.json`.
It derives navigation parents from `docs.json`, outgoing links from content, and incoming links from those edges.
It counts imported content and hidden panels without treating static counts as rendered measurements.

`publication.py` admits the exact candidate after canonical native, declaration, projection, reader, prose, contract, and rendered procedures complete.
Reviewed associations bind imported authored bytes, canonical Claim statements, and contract-owner bytes.
A change to either side needs a new review.
Use a commit in `origin/main` as the source baseline for `reviewedSourceRevision`.
Record the exact accepted inputs for the candidate in the association.
A reviewed source revision more than five days older than HEAD requests maintenance.
Age neither erases recorded evidence nor establishes fresh proof.
This rule uses commit timestamps, not the wall clock.
Each published Claim also needs a source declaration citation or an executable test citation.
Declaration presence proves syntax, not semantic support or a passing test.
Fetch `origin/main` with full history before source qualification if the local checkout lacks that history.
The report preserves `failed`, `stale`, `unresolved`, `not-assessed`, and `mismatched` obligations separately.

Routine source checks use `code_kb.py check-source-integrity --strict` to separate malformed references from current declaration drift.
A missing `code_sources` path is a malformed reference in every mode.
The legacy `check --strict` command still needs current declarations.
`check-documentation-inputs` alone does not establish either result.

`okf_public.py --check` reproduces unchanged explanations against the immutable commit that last changed the recorded projection.
Its report names that commit and records publication as `not-assessed`.
Changed canonical explanations still need matching Claims and generated output.
Current source assessments remain outside tracked projection bytes.
`okf_public.py --check --current` examines the candidate against current source for publication admission.
Generation does not promote or qualify a snapshot.
Both `--check` and `--write` reject `OKF_REPOSITORY_LINK` before any write when a page under `docs/public` links to an untracked repository path.
The failure names the page and the missing `target`.

```shell
mise exec -- uv run --locked --project docs/internal/tooling python docs/internal/tooling/reader_contracts.py --report build/reports/documentation/reader-contracts.json
mise exec -- uv run --locked --project docs/internal/tooling python docs/internal/tooling/publication.py --rendered-report build/reports/documentation/rendered/receipt.json --prose-report build/reports/documentation/prose/receipt.json --report build/reports/documentation/publication.json
```

The source-only command qualifies a complete current candidate without a browser.
It is stricter than routine integrity acceptance.
It runs the same native, association, projection, reader, prose, and contract obligations.
The source report records rendered behavior and publication as `not-assessed`.
A qualified source report cannot supply a rendered receipt.

```shell
mise exec -- uv run --locked --project docs/internal/tooling python docs/internal/tooling/publication.py --source-only --prose-report build/reports/documentation/prose/receipt.json --report build/reports/documentation/source-qualification.json
```

Outside Gradle, prepare the declaration parser and pass its classpath to the qualification process:

```shell
mise exec -- ./gradlew prepareKnowledgeParser
KAST_KNOWLEDGE_PARSER_CLASSPATH="$(cat build/reports/documentation/knowledge-parser-classpath.txt)" \
  mise exec -- uv run --locked --project docs/internal/tooling python docs/internal/tooling/publication.py \
  --rendered-report build/reports/documentation/rendered/receipt.json \
  --prose-report build/reports/documentation/prose/receipt.json \
  --report build/reports/documentation/publication.json
```

Missing parser evidence remains `not-assessed` and cannot qualify publication.

Before publication, run the rendered procedure and the full publication command for the exact candidate.
Source qualification does not grant publication authority.

The [rendered runner](rendered/README.md) defines its browser, preview, interaction, and screenshot scope.
The prose receipt runner, `prose_assessment.py`, runs the terminology, example, Mintlify, callable, and glossary contract checks for the exact candidate.
Neither successful admission nor prose metrics prove reader comprehension or native task completion.

## Host background refresh

`kast-knowledge-refresh` plans an isolated refresh without changing the checkout.
Use the command through the repository's `mise` environment:

```shell
mise exec -- kast-knowledge-refresh --repo "$PWD" --state-dir "$HOME/.local/state/kast-knowledge" --host pi --plan
```

`--run --bootstrap` explicitly creates an owned clone and worktree from fetched `origin/main`.
The runner installs locked documentation dependencies there, then invokes the selected host.
Pi defaults to `openai-codex/gpt-6.1-terra`; `--host codex` uses the installed Codex CLI.
Both hosts use the locked OpenWiki MCP runtime, not a global package.
The agent reviews evidence through the native page lifecycle.
It must not commit, push, or publish.
The runner checks final Git scope and retains the worktree and a structured outcome for review.
This check is not a sandbox and cannot prove that no transient effects occurred.

`--launchd-plan` prints a daily 09:00 user-agent recipe without installing it.
After this command is available on the host's checkout, review that recipe before loading it with the host scheduler.
Do not start the job from a checkout that lacks this command.
On an ephemeral cloud host, invoke `--run --bootstrap` from the environment's authorized startup hook.
A cloud session does not establish a persistent schedule.
A completed agent process is an unverified candidate, not publication admission.

## Shared OKF projection

`okf_public.py` reads `docs/okf-public.json`, tracked OKF pages, their Claim sidecars, and cited source files.
`markdown/project-okf.ts` changes actual CommonMark link destinations and adds scoped heading anchors.
Code literals keep their original text. Shared concepts use one generated snippet across public routes.
Presentation metadata and existing diagrams remain in the route manifest.

The manifest's optional `assets` list projects static aliases under `docs/public/examples/` from canonical JSON files.
Each alias keeps the exact source bytes, including historical revision qualifications.
The projector rejects unsafe paths, missing sources, duplicate destinations, and a destination that overwrites a configured source.
The parity procedure rejects changed or missing alias bytes.
Keep the canonical file as the only authored source.

From the repository root, regenerate the public views:

For new OKF pages, stage the canonical pages and their Claim sidecars before this command.

```shell
mise exec -- uv run --locked --project docs/internal/tooling python docs/internal/tooling/okf_public.py --write
```

Use `--check` to reject changed outputs without a write.
Write mode creates missing generated routes from the manifest. Missing authored pages still reject the projection.
The update workflow does not project partial native work into accepted public views.
Native completion alone does not establish publication qualification or supply prose and rendered receipts.
The provenance report keeps page and sidecar digests, Claim identities, resources, recorded versions, and current file digests.
`MATCHED` means that a whole-file evidence digest matches current bytes.
`CHANGED` means that those bytes differ. `NOT_ASSESSED` keeps opaque or range versions without a freshness claim.
The public view qualifies changed evidence and evidence without assessment.
No digest comparison proves semantic truth.

Missing source files, untracked evidence, unreconciled page edits, parser failures, and undeclared public pages reject the projection.
The projector does not change OpenWiki pages, Claims, indexes, or run state.
Use the native OpenWiki lifecycle for shared prose changes.

`verifyPublicKnowledge` reproduces the recorded projection without changing historical input identities.
The documentation CI lane runs the same parity procedure.
Legacy generated-by labels remain stable provenance after private-source relocation.
Executable commands use the current paths under `docs/internal/tooling/`.

## Provenance

The JSON parser, renderer, and schema derive from Slopsentral revision `154e0bb4bd273052506c12c46aca01ded166fe24` under its MIT license.
The source files were `source/skills/controlled-technical-writing/scripts/glossary_json.py` and `references/glossary.schema.json` under that skill.
The imported parser keeps its grammar, fixed concept values, scope rules, and views.
Kast replaces the shared command adapter with typed reports and adds rule parity rejection.
The schema import keeps its original bytes, examples, and constraints.

| Imported source | Original SHA-256 |
| --- | --- |
| Parser and command adapter | `577da74f8ce7ddd05ce12965cbf02a1993f3b8bc687d541fb59d3026a3ede5c1` |
| JSON schema | `28cd5fddb1a57778efadb17b398ce527caf6dea980f512116e6f23c688082251` |

The shared tool retirement at Slopsentral revision `5c2ec0221f839b27a7984984d8e92e11c8f437f2` does not change Kast terminology ownership.
