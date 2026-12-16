# Cloud session tools

A Claude cloud session runs this repository's mise tasks with the toolchain that `mise.toml` pins. Without this setup, a session has only the image's tools: Java 21, Node 22, and Go 1.24, and no running container runtime. Then Gradle, `mise run prose`, `mise run ci:portable`, and `mise run ship --check-only` cannot run.

## Install

The environment's setup script runs this after the cloud seed restore:

```bash
cd /home/user/kast && config/cloud-session/kast-cloud-tools install
```

`install` does these things:

1. It runs `mise install` for the tools that `mise.toml` pins: the Temurin JDK, Node, Go, uv, and jq.
2. It links each pinned tool into `~/.local/bin`. The agent's shell in a session is not a login shell, and its shell snapshot sets the environment after any startup file. The snapshot's `PATH` puts `~/.local/bin` before the image's tools (Java 21, Node 22, Go 1.24), so the links win.
3. It sets `org.gradle.java.home` to the pinned JDK in `~/.gradle/gradle.properties`. The shell's `JAVA_HOME` stays at the image's Java 21, which a session cannot change, and `build-logic` needs JVM 25. Plain `./gradlew` then runs its daemon on the pinned JDK. It also sets `org.gradle.workers.max` to 2, or to `KAST_CLOUD_GRADLE_WORKERS`, for the memory limit below.
4. It writes a `docker` wrapper to `~/.local/bin`. The image has Docker, but nothing starts its daemon, and a daemon that setup starts does not survive into the session: its process and socket file remain, but nothing listens. The wrapper asks the daemon for `_ping`. If no answer comes, it stops the old processes, removes the socket file, and starts `dockerd`.
5. It writes `/etc/uv/uv.toml` with `system-certs = true`. Sealed verification runs uv with a scrubbed environment, which lacks the session's CA variables. The system certificate store holds the CA of the session's TLS gateway.
6. It writes `/etc/profile.d/zz-kast-cloud-tools.sh` for login shells: the tool directories on `PATH`, `JAVA_HOME`, `LC_ALL=C.UTF-8`, and the seed's Gradle home (`config/cloud-seed/README.md`) when `GRADLE_USER_HOME` is not set.

The environment sets `LC_ALL=C.UTF-8`, because some Gradle tests read non-ASCII sources. `mise run` tasks set the pinned tools and `JAVA_HOME` themselves.

The cloud environment saves the result after setup, so a later session starts with the tools. Only the Docker daemon starts again in each session.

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
- A session has about 15 GiB of memory and four CPUs. The Gradle daemon can use 8 GiB of heap, and each worker can start a test JVM. With four workers, or with a second daemon, the kernel stops the daemon during `ci:source`, and the log reports `Gradle build daemon disappeared unexpectedly`. So `install` limits Gradle to two workers. Run no other Gradle build during a ship. After that message, run `mise run gradle --stop`, then ship again.
- `ci:mac-reset` and the product chain need macOS.
