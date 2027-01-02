---
type: Engineering Guide
title: "Kast documentation website"
description: "Read before adding, changing or removing a page, a redirect or the README."
resource: "repo://docs"
tags: [kast, navigation]
timestamp: "2026-12-31T23:59:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: config/knowledge/surfaces.py
  - path: docs/public/docs.json
  - path: experiments/evidence/evidence.py
x-slopsentral-claims: |
  claim people-surfaces "People read two things: the root `README.md` and the pages of the website in `docs/public`."
    in docs/AGENTS.md#where-people-read
    pins symbol config/knowledge/surfaces.py::reader
  claim github-exceptions "A page can link to three GitHub addresses: the repository, its issues, and a private security report."
    in docs/AGENTS.md#links
    pins symbol config/knowledge/surfaces.py::GITHUB_ACTIONS
    pins symbol config/knowledge/surfaces.py::link_fault
---

# Kast documentation website

## Where people read

People read two things: the root `README.md` and the pages of the website in `docs/public`.
Every other Markdown file is a guide for agents, ships in the agent plugin, or is a copy of another project's file. `mise run knowledge` refuses any other page.

| Page | It answers |
| --- | --- |
| [Start](public/index.mdx) | What does Kast do for me, and how do I set it up? |
| [Read an answer](public/answers.mdx) | What can I do with this answer? |
| [Commands](public/commands.mdx) | Which command answers my question? |
| [Start new machines faster](public/baselines.mdx) | How do I skip the first wait on a new machine? |
| [Evidence](public/evidence.mdx) | Why believe the word *complete*, and what is not proven? |
| [Fix a problem](public/fix-problems.mdx) | What went wrong, and what do I do? |
| [README](../README.md) | What is it, and how do I start? |

## Add or change a page

- Add a page only for a reader's question that no page answers. Add one at a time.
- Leave out how Kast works inside. State a fact only when it changes what the reader does next. An option belongs in `--help`, and an agent's procedure belongs in the [shipped skill](../agent-tools/skills/kast/SKILL.md).
- Start with a line of code or a question. Give the example first, then the rule. Keep a paragraph to one thought.
- State what is true. Put a limit beside its claim.
- Pin each fact that can change to its source, in the page's `x-slopsentral-claims` block. Follow [guide maintenance](../guidance/guide-maintenance.md).
- Never type a measured number. [The evidence rules](../experiments/AGENTS.md) say where a number comes from.
- When you rename or delete a page, add a redirect to `docs.json`. A published address keeps working.

## Links

- A link in the README goes to `https://kast.michne.com`. A link on a page starts with `/`.
- A page can link to three GitHub addresses: the repository, its issues, and a private security report.
- The check refuses every other link, and a link to a page or heading that does not exist.

## Check

Run `mise run knowledge` for the pages, links and claims, `mise run evidence` for the numbers, and `mise run docs:all` for these and the Mintlify build.
Look at the changed page with `mise run docs-preview`, at desktop and phone width.
