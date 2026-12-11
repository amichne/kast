# Cloud session tools

A Claude cloud session runs this repository's mise tasks with the toolchain that `mise.toml` pins. Without this setup, a session has only the image's tools: Java 21, Node 22, and Go 1.24, and no running container runtime. Then Gradle, `mise run prose`, `mise run ci:portable`, and `mise run ship --check-only` cannot run.

## Install

The environment's setup script runs this after the cloud seed restore:

```bash
cd /home/user/kast && config/cloud-session/kast-cloud-tools install
```

`install` does four things:

1. It runs `mise install` for the tools that `mise.toml` pins: the Temurin JDK, Node, Go, uv, and jq.
2. It writes `/etc/profile.d/zz-kast-cloud-tools.sh`. Each login shell of the session then:
   - puts the directories of the pinned tools first on `PATH`. It does not use mise shims, because a shim fails in a copy of the checkout whose `mise.toml` mise does not trust, such as a sealed verification copy;
   - sets `JAVA_HOME` to the pinned JDK, because a Gradle toolchain does not find a JDK through `PATH`;
   - sets `LC_ALL=C.UTF-8`, because some Gradle tests read non-ASCII sources;
   - uses the cloud seed's Gradle home (`config/cloud-seed/README.md`) when `GRADLE_USER_HOME` is not set, so Gradle downloads only what the seed lacks;
   - starts the Docker daemon if it does not run. The image has Docker, but nothing starts its daemon.

3. It writes `/etc/uv/uv.toml` with `system-certs = true`. Sealed verification runs uv with a scrubbed environment, which lacks the session's CA variables. The system certificate store holds the CA of the session's TLS gateway.

4. It links each pinned tool into `~/.local/bin`.

The agent's shell in a session is not a login shell, so it does not read `/etc/profile.d`. Its shell snapshot also sets `PATH` after any startup file. So set the environment variable `BASH_ENV=/etc/profile.d/zz-kast-cloud-tools.sh` in the environment's settings (a session cannot set it). Each `bash -c` then reads the profile for `JAVA_HOME`, `LC_ALL`, `GRADLE_USER_HOME`, and the Docker daemon. The links in `~/.local/bin` give the pinned tools on the snapshot's `PATH`, where that directory comes before the image's tools.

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

- `mise run ship` pushes to `main`. A cloud session can push only its own branch, so there use `mise run ship --check-only`, or a pull request with the `queue` label.
- `ci:mac-reset` and the product chain need macOS.
