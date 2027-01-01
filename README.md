# Kast

**Let your coding agent ask the compiler.**

Does this line call `AccountStore.get`?

```kotlin
val account = accounts[id]
```

The word `get` isn’t on the line, so a text search skips it. The compiler can’t skip it. To build the line, it had to decide which `get` those brackets mean.

Kast lists the callers, uses and implementations of your Kotlin and Java code, by file and line. Then it tells you whether the list is complete.

## Start

You need a Gradle project, and an Apple silicon Mac or Linux x86-64.

```shell
# Mac
brew install amichne/tap/kast && kast install

# Linux
/bin/bash -c "$(curl -fsSL https://raw.githubusercontent.com/amichne/kast/main/install.sh)"
```

Connect Claude Code, Codex, GitHub Copilot or Pi, then start a new session:

```shell
kast agent install
```

> Use Kast to find every use of `submitOrder`, tests too. Is that all of them?

Your first question in a project runs its Gradle build with your permissions, so ask only in a project that you trust.

## Read more

- [Start](https://kast.michne.com/)
- [Read an answer](https://kast.michne.com/answers)
- [Commands](https://kast.michne.com/commands)
- [Start new machines faster](https://kast.michne.com/baselines)
- [Evidence](https://kast.michne.com/evidence)
- [Fix a problem or report one](https://kast.michne.com/fix-problems)

Kast is free software under GPL-3.0-only. JetBrains doesn’t make or endorse it.
