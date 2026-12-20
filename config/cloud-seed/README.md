# Cloud seed

A Claude cloud session that opens this repository restores a prepared Gradle home and Kast index. Its first query can reuse the local dependencies and library indexes.

## What the seed holds

`ghcr.io/amichne/kast-cloud-seed:<commit>` is a files-only image. Its layers hold:

- the Gradle home that preparing `<commit>` filled: the Gradle distribution, the dependency cache, artifact transforms, and the rest;
- the index that `kast index export` wrote for `<commit>`, and a manifest that names the Kast build and the paths.

An index records the absolute paths of Kast's store and Gradle home, which are under `HOME`. So the seed is made where a cloud session works: Ubuntu 24.04 on x86-64, as root, with `HOME=/root`. `settings.sh` records these facts. A restore refuses a seed whose store or Gradle home path differs from its own.

The checkout path is not part of the seed. A session indexes the files of its fresh clone again in any case, and the index for other workspaces holds no project storage. `settings.sh` derives the session's checkout, `/home/user/<repository name>`, from the repository. `produce` prepares the checkout at another path on purpose, so each verification also proves that the seed does not depend on the checkout path.

Keep compatible Gradle transforms and their file modification times intact. A scan can queue zero library files and still leave index updates for the first query. Kast's own build gives newly extracted IntelliJ SDK JARs a [reproducible modification time](../../docs/reviews/workspace-startup.md#reproducible-intellij-libraries). Producers and recipients need matching transform versions. Leave existing caches and checkout timestamps alone so IntelliJ can detect real changes.

If a restore changes the times of cached JARs, import still keeps the library indexes of each JAR whose bytes match the digest that export recorded.

<a id="private-checkouts-at-a-fixed-path"></a>

## Reuse a private Gradle model at another checkout path

The shared image contains a portable index. A trusted producer can also save a [prepared archive](../../docs/public/reuse-index.mdx#reuse-the-gradle-model-across-checkout-paths) in private storage. It includes absolute project paths and Gradle model data. Keep it out of public images.

Pin the same `CLOUD_SEED_IMAGE` on both machines. Its Kast build must support version 3 archives. Set the Gradle home, JVM, import environment and user properties, including the trust store, before preparing the producer. Use matching settings on the recipient.

```bash
# Producer, after the usual cloud restore
kast workspace wait
kast index export --include-project --output "$HOME/prepared.zip" --json

# Fresh session, after copying that private ZIP, before the first request
config/cloud-seed/kast-cloud-seed restore --private-index "$HOME/prepared.zip"
kast workspace wait
```

Check for `manifest.schemaVersion` 3 and `manifest.buildInputs` in the export result. The private option downloads the Gradle layers, skips the public index layer and imports your ZIP without deleting it. If Kast and the dependencies are already installed, use just `kast index import --input "$HOME/prepared.zip"`.

At a different checkout path, matching Gradle build files let Kast move the model to the new root. The Host checks the import identity, tracked inputs, libraries, JDKs and source roots before reusing it. A different build or an older archive gets only the portable index at a new path. A damaged archive fails import. Choose the default index for builds that configure themselves differently based on the checkout path.

Reusing a model skips the Gradle import that would create generated sources. For example, the Kast build generates Kotlin DSL accessors in `build-logic/build/generated-sources`. Restore matching generated sources separately when analysis needs them, or use the default index to run Gradle.

After the first wait at a new path, check the recipient container's `state/log/idea.log`. A successful move logs `kast_gradle_model_relocation outcome=RELOCATED`. Look for `kast_managed_import_reuse outcome=CURRENT` in the same startup to confirm that the Host accepted the model. The `verify` command checks library and JDK index reuse, which can succeed even after a fresh Gradle import.

The [checkout benchmark](../../docs/reviews/relocatable-gradle-index.md) compares all three archive versions on the Kast repository and repeats the comparison with identical generated sources.

## Publish

`.github/workflows/cloud-seed.yml` runs after each developer release. It seeds the commit of the newest developer build with that build:

1. `mise run cloud-seed:produce` prepares the commit in a fresh Ubuntu container and writes the image context.
2. `mise run cloud-seed:build` and `mise run cloud-seed:push` publish `kast-cloud-seed:<commit>`.
3. `mise run cloud-seed:verify` restores that image in another fresh container, as a session would. Verification fails if IntelliJ queues any library or JDK files during the scan.
4. `mise run cloud-seed:promote` points `latest` at the verified image.

A push to another branch that changes the seed runs steps 1 to 3 for that branch's head, and also tags the image `branch-<name>`.

When the commit already has a seed, steps 1 and 2 are skipped. Steps 3 and 4 still run, because a seed that exists may have failed verification, and `latest` may not point at it yet.

Step 1 starts from the previous seed: the branch's own tag, then the seed of the nearest first-parent ancestor, then `latest`. It restores that seed's Gradle home, and its index when the same Kast build made it, so preparing the commit downloads and indexes only what changed. The repository's Actions cache is not used: main CI's Gradle caches already fill it. `CLOUD_SEED_COLD=1` starts from nothing.

## Download only the index

Use this option before opening a new worktree when Kast and the Gradle dependencies are already installed. Run it once for the shared store. A running Host can keep serving the original checkout.

In [three trials per condition on Kast](../../docs/reviews/workspace-startup.md#optional-download-for-the-first-checkout), the 433 MB layer took a median 34.175 seconds to download, verify and import. Including that time, the first complete affected report took 116.905 seconds with the index and 201.237 seconds without it. Transfer speed and the set of dependencies affect the saving.

Prefer a seed made with the same SDK and Gradle transforms as the checkout. A change to Kast's IntelliJ library extraction code gives Gradle new paths for those JARs. An older seed can still pass import checks and require a one-time library indexing pass.

```bash
cd /home/user/kast
config/cloud-seed/kast-cloud-seed restore-index
kast workspace wait
```

The optional argument to `restore-index` is the Gradle checkout. It defaults to the repository containing the script. Set `CLOUD_SEED_IMAGE=ghcr.io/amichne/kast-cloud-seed:<commit>` to select a trusted build. The default tag is `latest`.

The public image targets Linux x86-64 with `HOME=/root` and the default Kast store and Gradle home. The script checks the image labels before downloading the index layer. On a different layout, use a [compatible export](../../docs/public/reuse-index.mdx) or let Kast prepare the worktree locally. Keep the paths and trust settings your installation uses.

The script downloads only the last layer of the format 2 image. It refuses a layer larger than 1,000,000,000 bytes and verifies its length and SHA-256. It reads the portable ZIP into private temporary storage and runs the installed `kast index import`. Allow space for the layer, ZIP and expanded index during import. The script removes its temporary files on exit.

Import replaces the snapshot for that IDE distribution and Gradle home, including any private prepared snapshot in the same slot. Skip this download if you already have a usable snapshot. Existing workspaces keep their own storage. This command does not install Kast, write Gradle properties, change trust or create a workspace. The first request imports the build and indexes the worktree's sources.

## Restore in a cloud session

The environment's setup script runs after the repository is cloned:

```bash
cd /home/user/kast && config/cloud-seed/kast-cloud-seed restore
```

`restore` reads the image labels, installs the Kast build that made the seed, downloads the layers in parallel while Kast installs, checks each layer digest, unpacks the Gradle home, and imports the index. The cloud environment saves the result after setup, so later sessions start from it.

`restore` also writes a trust store to the Gradle home's `gradle.properties`. Kast's Gradle daemon runs on Kast's own runtime, which does not trust the CA of the session's network gateway, so without it Gradle cannot download a dependency that the seed lacks. The trust store comes from `JAVA_TOOL_OPTIONS`. The setup script runs before the session sets that variable, so there `restore` uses `/etc/ssl/certs/java/cacerts`, which already holds the gateway CA. `verify` fails with `TRUST_STORE_MISSING` where that file exists and the Gradle home names no trust store.

With the default public index the session's first query still imports the Gradle project. Every fresh clone needs a scan of its own source files.

## Measured cost

A cloud session restored the seed for `ee773bb34` on 2026-12-10:

| Step | Wall time |
|---|---|
| `kast-cloud-seed restore` (download and install overlap) | 62 s |
| first preparation: Gradle import and checkout indexing; no library or JDK file indexed again | 98 s |
| first `kast find` | 5.5 s |

The store holds 7.7 GB, of which the Gradle home is 4.0 GB.
