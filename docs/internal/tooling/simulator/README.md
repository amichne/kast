# Simulator

`simulator.html` is the hands-on page that new readers open from the overview. It replays documented answers in the browser and runs no Kast.
`render.mjs` embeds it in `docs/public/simulator.mdx`, because the hosted Mintlify site serves no HTML files.
Edit `simulator.html` or `render.mjs`, never the MDX.

From the repository root, regenerate and check the page:

```shell
mise run generated --write simulator
mise run generated simulator
```

Open `simulator.html` in a browser to try a change on its own. In the docs page it sizes its frame and follows the site's light or dark setting.

Its examples, commands and rejections are claims. Check them against [finding uses](../../../public/find-uses.mdx), [test calls](../../../public/test-calls.mdx), [value flow](../../../public/value-flow.mdx) and [troubleshooting](../../../public/fix-errors.mdx) before you change them.
