# Project map

The Kast project map is one HTML page that walks Kast along seven layers: modules, lanes, lifecycles, compiler flows, data handling, sessions and seeding, and caching.
A Connections view joins every step across those layers. A guided tour opens on a browser's first visit.
It is published twice: as the docs page [`/project-map`](../public/project-map.mdx) and as a public [Amp visual](https://ampcode.com/artifacts/visuals/kast-project-map-0331a4ec-d6f1-436a-bf5a-4f407a98fdd9).

## Sources

- `data/modules.json` comes from `gradle/projects.tsv`, each `build.gradle.kts`, and Git history up to the commit it records.
- `data/layers/*.json` holds the five traced layers. Each step names the modules and files it describes. The authors traced them from the owning guides and source.
- `data/mined.json` and `data/mined-extra.json` hold the sites of each declaration in the cited Kotlin files. `kast find` reported them. `data/kast-version.txt` records the Kast version that mined them.
- `page/template.html` and `page/script.js` draw the page from that data. The page uses only the color tokens of an Amp visual.
- `page/tokens.css` stands in for those tokens outside Amp. `page/frame.js` and `page/page.mdx` embed the page in the docs site.

Uses count production code only. `mine.py` mines a renamed file's declarations again on its next run.
The assembler reports each step file or module that no longer exists.

## Rebuild

Use Python 3.12 or later, Node with `npx`, and Git. Mining also needs `kast` on `PATH` and a prepared workspace.
From the repository root:

```shell
python3 docs/project-map/modules.py
python3 docs/project-map/mine.py
mise run generated --write project-map
python3 docs/project-map/assemble.py build/project-map/kast-project-map.html
```

`mine.py` skips names it has already mined. Delete both mined files to mine every name again.
The generator writes the docs page. Never edit `docs/public/project-map.mdx`.
For an `.html` path, `assemble.py` writes the Amp visual and minifies it with esbuild through `npx`. It prints each problem it finds.

To preview the page outside Amp, add stand-ins for its color tokens:

```shell
python3 docs/project-map/preview.py build/project-map/kast-project-map.html dark build/project-map/preview-dark.html
```

Publish the assembled file as the Amp visual artifact linked above to update the shared page.
