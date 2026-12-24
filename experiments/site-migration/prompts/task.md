You are working in a Git checkout of the public repository {repository}. The working directory is its root.

## Task

{change}

The declaration to migrate away from is `{name}`, declared in `{file}` at line {line}:

```
{header}
```

## Rules

- Migrate every use of this declaration in the repository: every module, production and test sources, Kotlin and Java.
- Keep the declaration itself exactly as it is. Do not change, move, annotate or delete its header line: code outside this repository still uses it.
- Do not change behavior beyond the migration. Change nothing that the migration does not need.
- The project must still compile. This command compiles every module and must succeed when you finish: `{compile_command}`
- The machine has no route to new dependencies; use `--offline` with each Gradle command.
- Do not commit. Leave your changes in the working tree.
- You have {minutes} minutes. When the migration is complete, stop and say what you changed.
