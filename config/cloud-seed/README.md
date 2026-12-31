# Cloud seed

A fresh development workspace can restore a prepared Gradle home and Kast index before its first query. The development image, checkout and agent credentials stay separate.

## What the seed holds

`ghcr.io/amichne/kast-cloud-seed:<commit>` is a files-only image. Its layers hold:

- the Gradle home that preparing `<commit>` filled: the Gradle distribution, the dependency cache, artifact transforms, and the rest;
- the index that `kast index export` wrote for `<commit>`, and a manifest that names the Kast build and the paths.

The IntelliJ index records absolute library and JDK paths. Gradle artifact transforms live under Kast's Gradle home. Changing the file owner cannot relocate those paths. One producer builds two layouts on Ubuntu 24.04 x86-64, each with an empty store.

| `CLOUD_SEED_USER` | Home | Revision tag | Verified tag |
|---|---|---|---|
| `root` | `/root` | `<commit>` | `latest` |
| `ubuntu` | `/home/ubuntu` | `<commit>-ubuntu` | `latest-ubuntu` |

[`settings.sh`](settings.sh) selects the tag from the home. Restore checks the platform, format, home, store and Gradle paths before fetching layers. The installed Kast importer checks the index against the runtime. The Gradle layers go directly under the user's matching private store. The manifest goes under `~/.local/share/kast-cloud-seed` for the Ubuntu user and `/opt/kast-cloud-seed` for root. No index bytes are rewritten.

Setup with `DEV_SEED=auto` reports cold preparation when the registry is unavailable or a layout fails preflight. Set `DEV_SEED=required` to require a seed or `DEV_SEED=off` to start cold. The registry keeps more seeds than the preview catalog keeps Kast builds. A seed whose build is no longer published thus fails preflight as `SEED_BUILD_UNPUBLISHED`, before anything is written. Bytes that do not match their digest always stop setup, because a changed seed is not an absent seed. A failed extraction, installation or import leaves `kast-cloud-seed.incomplete` in the user's data directory. Start with a fresh store after inspecting the failure. Setup refuses to reuse partial state.

The checkout path is not part of the seed. A session indexes the files of its fresh clone again in any case, and the index for other workspaces holds no project storage. `settings.sh` derives the session's checkout, `/home/user/<repository name>`, from the repository. `produce` prepares the checkout at another path on purpose, so each verification also proves that the seed does not depend on the checkout path.

Keep compatible Gradle transforms and their file modification times intact. A scan can queue zero library files and still leave index updates for the first query. Kast's own build gives newly extracted IntelliJ SDK JARs a reproducible modification time. Producers and recipients need matching transform versions. Leave existing caches and checkout timestamps alone so IntelliJ can detect real changes.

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

## Publish

`.github/workflows/cloud-seed.yml` runs after each developer release. It seeds the commit of the newest developer build with that build for both layouts. To reproduce a single layout, export `CLOUD_SEED_USER=root` or `CLOUD_SEED_USER=ubuntu` before running the tasks.

1. `mise run cloud-seed:produce` prepares the commit in a fresh Ubuntu container, resolves the CLI build inputs and writes the image context.
2. `mise run cloud-seed:build` and `mise run cloud-seed:push` publish the revision tag for that layout.
3. `mise run cloud-seed:verify` restores that image in another fresh container, as a session would. Verification fails if IntelliJ queues any library or JDK files during the scan, or if no scan lists a library.
4. `mise run cloud-seed:promote` updates both verified tags only after both layouts pass.
5. `mise run cloud-seed:prune` deletes the seeds that nothing refers to.

Production names each seed by digest. Verification restores that digest, and promotion copies the same manifest to the verified tag. Promotion checks both layouts before it changes a tag. When a verified tag already holds a later commit of `main`, the older run changes neither tag. Runs on `main` wait for each other, so no run stops between the two tags. If the registry rejects the second tag, the job fails and the tags hold different commits until the job passes again.

[`retention.py`](retention.py) keeps a seed for a stated reason: a pin in [`layers.sh`](layers.sh) of `main` or of any other branch, a verified tag, one of the ten newest seeded commits of `main`, or an age below seven days. An unknown tag also keeps its seed. When the registry does not list a pin of `main`, the task fails and deletes nothing.

A push to another branch that changes the seed runs steps 1 to 3 for that branch's head.

When the commit already has a seed, steps 1 and 2 are skipped. Steps 3 and 4 still run, because a seed that exists may have failed verification, and `latest` may not point at it yet.

### How the producer reuses work

Production and verification each start a fresh container from the verified development image pinned in [settings.sh](settings.sh). Both check its tool input label against `config/cloud-session/image key`. If the image is unavailable or the inputs changed, they install on bare Ubuntu. Update the digest after verifying a replacement development image. Both users reuse the system packages. Only Ubuntu can reuse the tools installed under `/home/ubuntu`. Root installs its own tools.

The [layer configuration](layers.sh) pins a verified cold manifest per layout. Step 1 restores its Gradle distribution, dependency cache, transforms and portable index while installing the requested Kast build. It checks the installation receipt against the requested commit. An unavailable or incompatible manifest permits cold preparation. A failed layer transfer or corrupt index stops production. The session trust store stays out of the producer.

The public Kast workflow saves one producer model per layout and set of build inputs. On a miss, the isolated container runs `kast index export --include-project` after the ordinary portable export. On a hit, it downloads only the pinned Gradle layers and supplies the saved ZIP to `kast index import`. The Host decides whether the model is current. Every run still scans this checkout and requires an exhaustive answer. A cache hit alone does not prove that Gradle import was skipped.

Actions caches can be read by forks. This workflow uses only public sources in a fresh container without credentials. The model lives outside the image context and contains no Gradle home. Keep developer workspaces and private checkouts out of Actions caches. For a local run, set `CLOUD_SEED_WORKSPACE` to a trusted ZIP in private storage, or to a new path there to capture the first model. Use separate files per layout and baseline.

### Publish changed layers

The cold [Dockerfile](Dockerfile) defines five layers. For each update, the producer compares the Gradle distribution, modules and transforms with their state immediately after restore. The comparison sorts paths, normalizes ownership and ignores directory modification times. It includes file contents, permission bits, link targets and file timestamps. A JAR timestamp change can invalidate an IntelliJ stamp.

With a baseline, `cloud-seed:build` stages replacement tar files. It normalizes directory timestamps and the index archive envelope to one second after the Unix epoch. It preserves the exported ZIP and Gradle file times. The mutable Gradle metadata and portable index are replaced each time.

On Linux x86-64, `cloud-seed:push` uses a checksum-pinned regctl binary and the Docker registry login. It references the unchanged compressed blobs directly, removes replaced descriptors and appends new layers with the index last. It checks the resulting manifest and reports changed and total compressed bytes. An empty machine can pull the complete image directly. Restoring requires no patch chain. A changed module cache replaces that entire layer.

A cold build uses Docker for all five layers. Only pin cold builds, since a derived image can order the independent Gradle layers differently.

### Bound transform growth

Every generation starts from the same pinned Gradle home. A producer never follows `latest` or restores the preceding output. The producer totals the uncompressed size of the transform directories across Gradle versions and refuses to publish above 2.5 GiB. Repeatedly carrying forward prior outputs grew transforms from 1.9 GB to 16 GB between 2026-12-10 and 2026-12-27 and raised restore time from 36 to 207 seconds.

To refresh the pins, run `CLOUD_SEED_COLD=1 mise run cloud-seed:produce` for each layout and complete steps 2 and 3. This skips both the Gradle baseline and the workspace model. Pin only verified cold builds. Changing the pins invalidates the workflow cache.

### Read the timings

Compare `kast-cloud-seed produce seconds` across runs. It includes checkout, catalog wait, bootstrap, workspace wait, first query, portable export, optional model export, dependency resolution and packaging. Bootstrap overlaps download and installation. The log reports `model=CURRENT` when IntelliJ accepts the imported model. Check the manifest’s `queued` counts and the separate transform byte total. Container setup and runner cleanup overlap outside the producer timer. Image assembly, push and verification run later.

The Gradle import can leave the Kotlin build tools' JARs out of the dependency cache. Before workspace preparation, the producer runs `./gradlew --no-daemon --configuration-cache --dry-run :cli:installDist` with Kast's JDK and Gradle home. Saving the task graph resolves the compiler inputs and generates Kotlin DSL accessors even when the Host skips Gradle import. The checkout and Gradle build cache stay out of the image. Only `caches/modules-2` travels. The first workspace can recreate its `kast-read-only` dependency snapshot from those files. The [cloud session check](../cloud-session/README.md#check-the-setup) runs the actual build after disconnecting the network.

## Download only the index

Use this option before opening a new worktree when Kast and the Gradle dependencies are already installed. Run it once for the shared store. A running Host can keep serving the original checkout.

The index layer for Kast is about 430 MB. It avoids most library indexing before the first answer. Transfer speed and the set of dependencies affect the saving.

Prefer a seed made with the same SDK and Gradle transforms as the checkout. A change to Kast's IntelliJ library extraction code gives Gradle new paths for those JARs. An older seed can still pass import checks and require a one-time library indexing pass.

```bash
cd /home/user/kast
config/cloud-seed/kast-cloud-seed restore-index
kast workspace wait
```

The optional argument to `restore-index` is the Gradle checkout. It defaults to the repository containing the script. Set `CLOUD_SEED_IMAGE=ghcr.io/amichne/kast-cloud-seed:<commit>` to select a trusted build. The default tag follows the layout table above.

The public tags cover the two Linux x86-64 layouts above with the default Kast store and Gradle home. The script checks the image labels before downloading the index layer. On a different layout, use a [compatible export](../../docs/public/reuse-index.mdx) or let Kast prepare the worktree locally. Keep the paths and trust settings your installation uses.

The script downloads only the last layer of the format 2 image. It refuses a layer larger than 1,000,000,000 bytes and verifies its length and SHA-256. It reads the portable ZIP into private temporary storage and runs the installed `kast index import`. Allow space for the layer, ZIP and expanded index during import. The script removes its temporary files on exit.

Import replaces the snapshot for that IDE distribution and Gradle home, including any private prepared snapshot in the same slot. Skip this download if you already have a usable snapshot. Existing workspaces keep their own storage. This command does not install Kast, write Gradle properties, change trust or create a workspace. The first request imports the build and indexes the worktree's sources.

## Restore in a cloud session

[`config/cloud-session/setup`](../cloud-session/README.md) runs `kast-cloud-seed restore`. Do not call `restore` from the environment's setup script yourself.

`restore` reads the image labels, installs the Kast build that made the seed, downloads the layers in parallel while Kast installs, checks each layer digest, unpacks the Gradle home, and imports the index.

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
