# Overview figures

`render.mjs` draws the six SVG figures for the overview, usage and callback guides into `docs/public/images/value`.
The figures are generated files. Edit `render.mjs`, never an SVG.

From the repository root, regenerate and check them:

```shell
mise run generated --write overview-figures
mise run generated overview-figures
```

The renderer highlights the Kotlin and Java code in the figures with [Shiki](https://shiki.style) and the Pierre light and dark themes from [`@pierre/theme`](https://www.npmjs.com/package/@pierre/theme) (Apache-2.0).
`package-lock.json` pins both packages, so the same source gives the same bytes.
Each SVG holds its light and dark colors and follows the reader's color scheme.
The figures use system fonts, so text width changes a little between platforms. Keep space at the end of each line.

The text in a figure is a claim. Check it against its owner, as [the documentation policy](../../documentation-structure.md#source-authority) requires, before you change it.
After a change, open each figure in a browser in light and dark mode.
