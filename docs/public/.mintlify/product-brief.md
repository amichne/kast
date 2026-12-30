# Product brief

## Description

Kast lets a coding agent look up Kotlin and Java code the way a developer does in an IDE. It works in Gradle projects.
Developers follow callers, implementations and usages all day. Without Kast, their agent usually searches text and they do those lookups for it.
Kast helps while the agent gets oriented, traces behavior, investigates a bug, plans a change, writes tests and reviews work. Code review is one application, not the introduction.
The answers come from the compiler's own analysis.
Three things set Kast apart from text search. It follows declarations instead of words, reports whether a list is complete and lets one answer start the next question.
Users describe their work naturally. The agent runs Kast's commands.
The native `kast` command is the primary interface, and `kast find` is the default lookup.

## Primary audience

Kotlin and Java developers who work with a coding agent or from a terminal.
The setup path supports a first installation without a checkout or an existing Kast CLI.

## Navigation and ownership

Give each major question a page in the relevant sidebar group. Use a short task label in the sidebar and the reader’s question as the page title. The overview title says what Kast is for instead. Keep JetBrains names out of titles, taglines and the site description, as the [JetBrains brand guidelines](https://www.jetbrains.com/company/brand/) require. In the text, say “the compiler” or “your IDE”. Name the IntelliJ platform only where a fact needs it. Keep options and exceptions with the task they support.

Keep setup, the question guide, answer interpretation, the CLI reference and troubleshooting visible. Use nested groups under `Guides` for the other tasks. Match the group names and order in the question guide.

Keep the first installation and query on `index.mdx`. Route readers by question from `use.mdx` and by command from `reference.mdx`. Keep callback attribution in `lambda-callers.mdx` and declared effect set authoring in `callbacks.mdx`.

`docs.json` owns navigation and redirects. Preserve published paths and section bookmarks when moving an answer.
`install.sh` owns installation. The Kast skill in `agent-tools/skills/kast` owns query wording and limits.

## Claims and limits

Show the evidence for an answer or explain the gap.
Only a complete, empty answer proves absence in the requested scope.
Source relationships do not prove runtime execution.
Do not invent successful transcripts or treat example output as a measured result.
