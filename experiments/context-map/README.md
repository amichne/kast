# Context map pilot

Give the agent the `starter` output at session start. It lists the configured plugin, guide directories, skill tasks and reference filenames. Examples and detailed explanations stay out of the starter.

Run from the Kast checkout with Python 3.12+, Git and Node. Install the locked tokenizer once. Subsequent lookups work offline.

```sh
npm ci --ignore-scripts --prefix experiments/context-map
python3 experiments/context-map/context_map.py starter
```

## Follow one task

Choose a file and a task from the starter. For example, the interface task names the command, package filters and evidence limits. Request its outline only if you need a sample or further detail.

```sh
python3 experiments/context-map/context_map.py read agent-tools/skills/kast/recipes.md#find-uses-through-an-interface-and-its-implementations
python3 experiments/context-map/context_map.py outline agent-tools/skills/kast/recipes.md#find-uses-through-an-interface-and-its-implementations
python3 experiments/context-map/context_map.py read agent-tools/skills/kast/recipes.md#example-exclude-fake-overrides
```

- `read FILE#slug` returns each ancestor's introduction and the requested section. Each introduction ends at the very next heading. A task read leaves out all children. A sample read includes its task's prerequisites and omits siblings.
- `read FILE` works for single-topic files. Join the directory ending in `/` to the indented filename. Use only issued references when adapting query examples.
- `outline FILE` lists headings with one-based source ranges. Add `#slug` to restrict the list to one branch.
- `scope kotlin/apps/management/build.gradle.kts` selects the root, distribution and distribution/cli guides in order. Read every governing guide in full before editing. Scope follows directory components, even for a proposed file.

## Find sections by tag

Use a task address when the starter already names the right task. Use tags to find a topic across files or list one kind of section.

```sh
python3 experiments/context-map/context_map.py tags --limit 100
python3 experiments/context-map/context_map.py tags agent-tools/skills/kast/recipes.md#details-distinguish-packages-from-directories
python3 experiments/context-map/context_map.py search topic/relations/dispatch topic/host/heap --limit 5
python3 experiments/context-map/context_map.py search '#kind/example' --limit 100
```

- `tags` lists the effective vocabulary in alphabetical order. Counts include source-only sections and count exact tags. `tags FILE#slug` shows one section's effective tags.
- `search` returns a section once if **any** query matches an effective tag or its slash-delimited descendants. For example, `topic/host` includes `topic/host/heap`. Matching ignores case. Omit the leading hash or quote it in a shell. Free text does not match.
- Results show the address and matching tags. Readable sections come first, then direct declarations take priority over inherited ones, then exact matches over descendants, then shallower headings and alphabetical addresses. Pass one address to `read` or `outline`.
- Set `[tags]` in [pilot.toml](pilot.toml). The default ceilings are 64 distinct effective tags across the catalog (`max_tags`) and 8 per section (`per_section`), including inferred tags. Exceeding either rejects generation. Both commands return 12 rows by default (`page_size`). Use `--limit` from 1 to 100 and follow the reported `--offset` for more. Each page is subject to the navigation byte budget.

## Tag a heading

[OKF §4](https://github.com/GoogleCloudPlatform/knowledge-catalog/blob/main/okf/SPEC.md) defines document tags in front matter. This pilot adds a local convention for headings using [Obsidian's nested tag syntax](https://help.obsidian.md/tags). Put a single tag-only line immediately below the heading, at column one. This keeps the heading and its address stable.

```md
# Kast recipes
#surface/recipes #kast

Run commands from the workspace root.

## Find uses through an interface and its implementations
#topic/relations/dispatch

Use the dispatch-sites recipe to trace calls through overrides.

### Details — Distinguish packages from directories
#topic/relations/dispatch/packages

Package filters match declarations by package name.
```

The nearest heading wins **within each namespace**, the part before the first slash. The H3 above keeps `#kast` and `#surface/recipes`, replaces the H2 topic and gets `#kind/details`. An untagged sibling inherits the H2 topic. Multiple tags declared together in one namespace coexist.

- Use ASCII letters, digits, underscores and hyphens, with a letter first and no empty path segments. Declare each tag once per line. Document defaults use a simple YAML list such as `tags: [kast, navigation]` or one item per dash, without hashes.
- Skills infer `#kind/skill`, `#kind/task` and either `#kind/example` or `#kind/details` from the headings. Guides and other resources default to `#kind/guide` and `#kind/reference`. A local `#kind/...` overrides that default.
- Tag lines count toward the source line limit. Navigation metadata stays out of `read` responses. Hashes in fenced examples stay in the body.

## Size limits

**Every successful `read` is at most 384 tokens and 1,792 UTF-8 bytes.** The check covers headings, inherited instructions, separators and the final newline. The locked `js-tiktoken` package counts ordinary text with `o200k_base`. The command rejects a missing tokenizer or oversized response. It never cuts a sentence, instruction or example to fit.

An oversized skill section rejects catalog generation. Split the source and rerun the command. For external guidance, an asterisk marks a source-only entry. On a guide directory it applies to `#scope`. Omit the asterisk from addresses. The tool rejects a source-only read and reports the location. Use `outline` to locate the original material. The bound applies to section reads. It cannot limit a host that loads whole files or the sum of multiple calls.

| View | Line limit | UTF-8 byte limit | Contents |
| --- | ---: | ---: | --- |
| `starter` (default) | 48 | 4,000 | Entry points and task addresses |
| `map --compact` | 100 | 20,000 | Guide summaries and all skill fragments |
| `map` | 200 | 20,000 | All guide headings, skill ranges and reference paths |
| `outline FILE[#slug]` | 200 | 20,000 | Only that file or branch |

These are navigation views with separate budgets. Overflow rejects the view before printing any of it. For an optional host integration, keep existing permission checks, full skill loading requirements and guide scope intact. This pilot changes no session hook and calls no model.

## Author a skill

| Heading | What belongs here |
| --- | --- |
| `# Kast recipes` | One resource title and the instructions needed for every task. |
| `## Find shared callers of A and B` | One decision or procedure with its required inputs, action and limits. |
| `### Example — Intersect two caller sets` | One worked sample. Put fenced commands, JSON or output here. |
| `### Details — Combine retained sets` | A separately addressable explanation, exception or option list under the relevant task. |

Use one H1 per skill file. Every section needs body text and owns at most 24 source lines, including its heading and excluding children. The response limits still apply to the combined parent and child text. A child must not rely on a sibling for an essential precondition. Link to a specific fragment when a separate task supplies additional context.

Use ATX headings without skipped levels, simple top-level `key: value` front matter inside `---` delimiters and backtick or tilde fences. For a slug the generator lowercases ASCII letters, replaces runs outside `a-z0-9` with one dash and trims edge dashes. GitHub Markdown links to `Example —` and `Details —` use two dashes after the label. The map accepts either form. Keep slugs unique per file. Reordering siblings preserves addresses. Update links when renaming a heading.

Keep OKF metadata and `## Scope` in module guides. The root guide uses `## Always`, `## Route by the change` and `## Before handoff`, and the [Engineering Dictum](../../guidance/engineering-dictum.md) has its own guide. Keep facts with their owners and follow [guide maintenance](../../guidance/guide-maintenance.md#rules). Generated references retain their existing owners.

## Choose inputs

Copy [pilot.toml](pilot.toml) and pass `--config PATH` before the command. Point `marketplace` at a tracked local Codex marketplace. To select specific entries, add `plugins = ["kast"]` at the top level. Omitting it selects all entries. Set `resources` to the additional tracked Markdown files or directories. Resource selection is independent of plugin selection.

The generator reads tracked names and current working files. Add new inputs to Git before testing. It discovers tracked `AGENTS.md` files and each selected plugin's `.codex-plugin/plugin.json`. A declared skills directory contains one folder per skill with `SKILL.md` and adjacent Markdown files. Hook paths are listed without execution. Use a trusted checkout with simple relative paths. External marketplaces, installed host inventories, arbitrary YAML and general Markdown parsing are outside this pilot.

## Verify

Run `python3 -B -m unittest discover -s experiments/context-map`. Tests cover exact size boundaries, sibling isolation, section links, deterministic maps, source selection, guide ordering, tag inheritance, search and vocabulary limits. The interface regression requires the command and both package flags in the task read, with the unrelated error details excluded.
