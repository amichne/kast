# Kast glossary tool

This directory owns the local grammar and reader view for `docs/glossary.json`, and the Markdown parser it uses.
It does not depend on a shared glossary service or installed plugin files.
The [documentation policy](../documentation-structure.md#glossary-ownership) defines its consumer commands.

## Inputs and outcomes

The parser checks the JSON schema first. It then creates fixed concept values.
It rejects duplicate keys, unknown fields, unknown variants, missing evidence, label collisions, invalid scopes, and unknown related concepts.
Source citations remain evidence references. The tool never fetches their URLs or proves their meaning.

The reader view, `docs/GLOSSARY.md`, comes from the parsed glossary.
`--render` writes it. `--check-render` rejects a stale view without changing its input files.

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

## Skill snippets

`skill_snippets.py` writes the callback sections of `agent-tools/skills/kast/public-cli.md` to `docs/public/snippets/skill/`, one `.mdx` file per section.
`callbacks.mdx` imports those files, so the site and the skill use the same words for each callback fact.
A snippet holds the lines under its heading, up to the next heading. Topic tag lines stay in the skill.
The projection rejects the run, and writes no file, for a missing or repeated heading, an empty section, an unclosed code fence, a link that is not absolute, or `<`, `>`, `{` or `}` outside code.
It exits `0` after it writes, and `2` with a `REJECTED` code otherwise. `mise run generated skill-snippets` proves that the committed snippets are current.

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
