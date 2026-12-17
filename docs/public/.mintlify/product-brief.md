# Product brief

## Description

Kast gives coding agents IntelliJ IDEA's compiler analysis for Kotlin and Java in Gradle projects.
The product shift is from inferring code meaning from text to working with compiler-resolved declarations and uses.
Users describe their work naturally. The agent runs Kast's commands.
The native `kast` command is the primary interface, and `kast find` is the default lookup.

## Primary audience

Kotlin and Java developers who work with a coding agent or from a terminal.
The setup path supports a first installation without a checkout or an existing Kast CLI.

## Navigation and ownership

Give each major question a page in the relevant sidebar group. Use a short task label in the sidebar and the reader’s question as the page title. Keep options and exceptions with the task they support.

Keep setup, the question guide, answer interpretation, the CLI reference and troubleshooting visible. Use nested groups under `Guides` for the other tasks. Match the group names and order in the question guide.

Keep the first installation and query on `index.mdx`. Route readers by question from `use.mdx` and by command from `reference.mdx`. Keep callback attribution in `lambda-callers.mdx` and declared effect set authoring in `callbacks.mdx`.

`docs.json` owns navigation and redirects. Preserve published paths and section bookmarks when moving an answer.
`install.sh` owns installation. The Kast skill in `agent-tools/skills/kast` owns query wording and limits.

## Claims and limits

Show the evidence for an answer or explain the gap.
Only a complete, empty answer proves absence in the requested scope.
Source relationships do not prove runtime execution.
Do not invent successful transcripts or treat example output as a measured result.
