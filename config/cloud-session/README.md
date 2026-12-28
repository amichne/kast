# Cloud session setup

This is the setup for a Claude cloud session that works on Kast. Use one command, `config/cloud-session/setup`.

## Configure the environment

Put this line in the environment's setup script. It starts in the folder that holds the checkouts:

```bash
[ ! -d kast ] || (cd kast && config/cloud-session/setup) || echo "Kast setup is incomplete" >&2
```

Also set `LC_ALL=C.UTF-8`, because some Gradle tests read non-ASCII sources, and allow the [network hosts](#network). Keep personal steps, such as a commit identity or agent plugins, in the environment's own script.

The script runs when the environment builds a fresh container. The environment then saves the disk, so later sessions start from the result.

Setup took 261 seconds in an empty Kast store on 2026-12-27, most of it the seed download. The first `kast find` then took 21 seconds.

## What setup does

1. **`tools`:** [`kast-cloud-tools install`](#pinned-tools) installs the tools that `mise.toml` pins. It comes first because the Gradle build, which the index needs, stops without uv.
2. **`restore`:** [the cloud seed](../cloud-seed/README.md) supplies the Kast build, the Gradle home and the library indexes. The steps after it are skipped when it fails.
3. **`gradle`:** `~/.gradle` becomes a link to the seed's Gradle home, so `./gradlew` and `mise run` download nothing that the seed holds. Do not set `GRADLE_USER_HOME`.
4. **`upgrade`:** Kast moves from the seed's build to the newest preview build. The seed can lag behind it.
5. **`index`:** Kast indexes the files of this checkout, for at most 150 seconds. The first query indexes the rest.
6. **`stop`:** the Host makes a settled stop, so the session's Host can reuse the index from the saved disk.

The last line gives the state of each step, such as `tools=passed restore=passed gradle=passed upgrade=passed index=passed stop=passed`. The exit status is 1 when a step failed. With the line above, the session still starts.

Run `setup` only in a fresh container. The seed refuses a container that already holds a Kast store, with `SEED_TARGET_EXISTS`.

## Work in the session

| To | Run |
|---|---|
| Ask about the code | `kast find NAME`, or another command from the Kast skill. The first query starts the Host. |
| Check a change | `mise run fast`, then `mise run module :MODULE` |
| Install the tools again after `mise.toml` changes | `config/cloud-session/kast-cloud-tools install` |
| Move to a newer Kast build | `kast stop --all`, then `kast upgrade --channel preview` |
| Land a change | `mise run ship --pull-request` |

If a session starts without Kast or its index, read the setup output for the state of each step.

## Check the setup

`mise run cloud-session:verify` runs `setup` on the committed `HEAD` in a fresh Ubuntu container. It then removes the network, and requires a complete Kast answer. It also requires a Gradle configuration with `--offline`, in a login shell and in a shell that reads no profile, as the agent's does. It does not compile, so it does not prove an offline build.

The [Cloud session workflow](../../.github/workflows/cloud-session.yml) runs this task when a branch changes what `setup` reads, and on `main` after each new cloud seed.

## Pinned tools

A Claude cloud session runs this repository's mise tasks with the toolchain that `mise.toml` pins. Without this step, a session has only the image's tools: Java 21, Node 22, and Go 1.24, and no running container runtime. Then Gradle, `mise run prose`, `mise run ci:portable`, and `mise run ship --check-only` cannot run.

`kast-cloud-tools install` does these things:

1. It runs `mise install` for the tools that `mise.toml` pins: the Temurin JDK, Node, Go, uv, and jq.
2. It links each pinned tool into `~/.local/bin`. The agent's shell in a session is not a login shell, and its shell snapshot sets the environment after any startup file. The snapshot's `PATH` puts `~/.local/bin` before the image's tools (Java 21, Node 22, Go 1.24), so the links win.
3. It sets `org.gradle.java.home` to the pinned JDK in `~/.gradle/gradle.properties`. The shell's `JAVA_HOME` stays at the image's Java 21. Plain `./gradlew` runs its daemon on the pinned JDK so the IntelliJ tests can load the platform's Java 25 classes.
4. It writes a `docker` wrapper to `~/.local/bin`. The image has Docker, but nothing starts its daemon, and a daemon that setup starts does not survive into the session: its process and socket file remain, but nothing listens. The wrapper asks the daemon for `_ping`. If no answer comes, it stops the old processes, removes the socket file, and starts `dockerd`.
5. It writes `/etc/uv/uv.toml` with `system-certs = true`. Sealed verification runs uv with a scrubbed environment, which lacks the session's CA variables. The system certificate store holds the CA of the session's TLS gateway.
6. It writes `/etc/profile.d/zz-kast-cloud-tools.sh` for login shells: the tool directories on `PATH`, `JAVA_HOME`, and `LC_ALL=C.UTF-8`.

`mise run` tasks set the pinned tools and `JAVA_HOME` themselves.

The saved disk keeps the tools. Only the Docker daemon starts again in each session.

## Network

The environment's network policy must allow these hosts in addition to the package registries:

| Host | Use |
|---|---|
| `mise-versions.jdx.dev`, `mise-java.jdx.dev` | mise version metadata |
| `dl.google.com` | Go downloads |
| `tuf-repo-cdn.sigstore.dev` | mise checks the release attestations of uv and jq |
| `deb.debian.org` | packages of the `ci:portable` image |
| `ghcr.io`, `pkg-containers.githubusercontent.com` | the cloud seed image |

The JDK and Node archives come from GitHub release assets and `nodejs.org`, which the policy allows.

## Container builds behind the session proxy

A cloud session reaches the network only through a proxy on loopback that intercepts TLS and forwards only HTTPS. When `HTTPS_PROXY` is set, `packaging/internal/verification/run-portable-tests-container.sh` builds the `ci:portable` image on the host network, passes the proxy, and gives the proxy's CA to the build as the `proxy_ca` secret (`~/.ccr/ca-bundle.crt`). With that secret, the image build uses HTTPS for apt. The image keeps neither the CA nor the proxy settings, and the test run stays offline. Elsewhere the build does not change.

## Limits

- A cloud session can push only its own branch. Ship with `mise run ship --pull-request`, which lands the checked commit through a pull request from that branch ([ship from a cloud session](../../.github/scripts/ci/README.md#ship-from-a-cloud-session)).
- A session has about 15 GiB of memory, and the ship's Gradle daemon can use 8 GiB of heap. Run no other Gradle build during a ship. An earlier build can also leave a Kotlin compile daemon of about 2 GiB. With either one, the kernel stops the ship's daemon, and the log reports `Gradle build daemon disappeared unexpectedly`. Run `mise run gradle --stop`, stop any remaining `KotlinCompileDaemon` process, then ship again.
- `ci:mac-reset` and the product chain need macOS.
