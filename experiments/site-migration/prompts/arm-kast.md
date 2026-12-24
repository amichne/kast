## Kast

Kast is installed, `kast` is on the PATH, and the workspace is ready. Kast answers from the compiler's own resolution. List the uses of the declaration with:

```
kast uses --name {name} --file {file} --line {line}
```

Read the Kast skill text at the end of this message before your first Kast command.

## Account for each use site

Before you stop, write the file `{account_file}` in the repository root. It is a JSON array with one object for each use site of the declaration at the starting commit: each site that Kast lists and each further site that you find.

```
[{"file": "path/from/the/root/File.kt", "line": 12, "status": "changed", "reason": ""},
 {"file": "path/from/the/root/Other.kt", "line": 40, "status": "residue", "reason": "why this use was not migrated"}]
```

- `line` is the line number at the starting commit, before your edits.
- `status` is `changed` for a site that you migrated, and `residue` for a site that you did not migrate. Each `residue` row needs its reason.
- The number of rows must equal the number of sites: selected = changed + residue.

## Kast skill text
