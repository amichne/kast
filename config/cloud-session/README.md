# Develop Kast on Linux

Use an Ubuntu 24.04 x86-64 workspace. The [development image](Dockerfile) contains tools.
The [seed](../cloud-seed/README.md) contains Gradle state and an exported library index.
Keep your checkout, worktrees and sign-ins outside both artifacts.

## Codespaces and local containers

After the [development image workflow](../../.github/workflows/dev-image.yml) promotes the first
image with the new lifecycle, open **Code → Codespaces → New with options** on the desired branch.
Choose Standard and wait for `.agents/setup` to finish. The [dev container](../../.devcontainer/devcontainer.json)
uses the same image for fresh creation and prebuilds. A prebuild can cache the runtime without
running personal enrollment. Open an existing Codespace to resume. Startup checks the installed
tools and reconnects only previously enabled remote services. No step starts an agent task.

For local use, open a trusted clone with **Dev Containers: Reopen in Container** or use the
[Dev Container CLI](https://containers.dev/supporting#devcontainer-cli) with Docker on Linux.

```bash
devcontainer up --workspace-folder .
devcontainer exec --workspace-folder . bash -lc 'docker info && mise tasks'
```

This configuration uses privileged mode for nested Docker. Use it only with trusted code
on an isolated host. The Ubuntu user needs write access to the checkout. A local bind mount
uses the host's permissions. To use an exact runtime, replace the image reference in a private
copy of the dev container configuration with `ghcr.io/amichne/kast-dev@sha256:<digest>`.
For a candidate before promotion, run `mise run dev-image:build` on a clean commit and use
`ghcr.io/amichne/kast-dev:<commit>` locally.

Keep sibling worktrees under `/workspaces` in Codespaces. On a local host, mount their parent
if they must survive a rebuild. Use **Codespaces: Rebuild Container** after image or tool changes.
The workspace persists, but a rebuild may replace the home directory. Save work first and expect
to sign in again. Restart retains the writable container. Never copy authenticated homes into a
prebuild. See [agent authentication, worktree review, phones and private SSH](ACCESS.md).

| Machine | CPU | Memory | DEV_PROFILE | Gradle workers | Heap |
|---|---:|---:|---|---:|---:|
| Thin | 2 | 8 GiB | `thin` | 1 | 2 GiB |
| Standard | 4 | 16 GiB | `standard` | 2 | 3 GiB |
| Evaluation | 8 | 32 GiB | `evaluation` | 4 | 6 GiB |

The dev container requests Standard. Adjust `hostRequirements` for a smaller machine and select
the machine type independently. Set `DEV_PROFILE` before creation or rerun
`DEV_PROFILE=thin .agents/setup` to change the user Gradle settings. Start with review work on
Thin. Its heap bound excludes the Host, the IDE and agent processes.

## Amp Orbs, Claude Cloud and independent hosts

Amp runs `.agents/setup` and `.agents/resume`. Claude Cloud runs `config/cloud-session/setup`
from the checkout and can use `.agents/resume` on restart. The root adapter also exposes Kast
at `/usr/local/bin/kast`. Set `CLOUD_SESSION_KAST_LINK` to select another writable path.
On a fresh independent Ubuntu host, run `.agents/setup` as the development user with sudo.
Use a dedicated home. Setup configures the user's Bash startup files, local executable links
and Gradle settings. In an already running shell, source `~/.config/kast/environment.sh`.
For a provider that snapshots a non-login shell, put `~/.local/bin` first on PATH and set
`LC_ALL=C.UTF-8`. Keep `GRADLE_USER_HOME` unset. Agents and remote access are optional.

Run setup again to apply changed pins or refresh dependencies. It checks the installed tools,
prepares the Python, documentation, Gradle and IDE dependencies and waits for Kast to index
the checkout. A settled stop lets the next query reuse that work. The default wait is 150 seconds.
Use `KAST_WORKSPACE_PREPARATION_WAIT=indefinite` when provisioning outside a provider deadline.
Read the phase summary on failure. Resume only checks persisted tools and the launcher.
It never invokes setup. Run setup to repair a missing or outdated installation.

- `DEV_SEED=auto` tries the matching seed in a fresh home. An unavailable or incompatible seed
  rejected before extraction reports `COLD_PREPARATION` and uses the supported preview installer.
- `DEV_SEED=required` makes a missing seed fatal on first setup. `DEV_SEED=off` selects cold preparation.
- An initialized workspace reuses its store. Extraction requires an empty target.
  After `SEED_INCOMPLETE`, inspect the failed restore and start with a fresh home.
  Never overlay an existing cache or edit opaque index paths.

## Ownership and publication

| Responsibility | Owner |
|---|---|
| Tool versions and archives | [mise.toml](../../mise.toml), [mise.lock](../../mise.lock), [.python-version](../../.python-version) and the locked [Mintlify CLI](../../.github/tools/mintlify/package.json) |
| System packages, shell environment and build dependencies | [kast-cloud-tools](kast-cloud-tools) and [Gradle preparation](prepare.gradle) |
| Setup, cold path and resume | [environment](environment) and the supported [installer](../../install.sh) |
| Seed production, admission, import and reuse checks | [kast-cloud-seed](../cloud-seed/kast-cloud-seed) and [layout settings](../cloud-seed/settings.sh) |
| Optional agent and remote capabilities | [access](access) |
| Image inputs and publication | [image](image) and [development image workflow](../../.github/workflows/dev-image.yml) |
| Offline readiness and answer checks | [cloud-session:verify](../ci/tasks/cloud-session.toml), [verify](verify) and [query.sh](query.sh) |

The image workflow builds the committed allowlist after changes to tool pins, system setup,
access tools, base or image definition. `config/cloud-session/image key` identifies the selected
Git inputs and base digest. Ordinary Kotlin and prose edits leave these layers alone. The workflow
pushes a commit tag, then a clean runner pulls the digest, checks its input label and runs the
shared offline verification. Only a passing main build can promote that digest to `latest`.
A change to a Gradle dependency belongs in a fresh seed after a developer release. Each producer restores the same
[pinned cold baseline](../cloud-seed/README.md#bound-transform-growth) in a fresh container. Kast admits the index against its runtime and format.
The checkout path can change. The store, Gradle and indexed library paths must match.

## Check a disposable environment

Run `mise run cloud-session:verify` for the root adapter. For the image use
`DEV_IMAGE=ghcr.io/amichne/kast-dev:$(git rev-parse HEAD) DEV_SEED=auto mise run cloud-session:verify`.
Use `DEV_SEED=off` for a cold run. The verifier disconnects the network before it builds
`./gradlew --offline :cli:installDist`. It requires a clean checkout without an existing distribution,
then checks the installed command and the newly compiled Control entry point. Both must return
exactly one expected declaration in this checkout with exhaustive coverage and complete evidence.
It also configures Gradle offline, queries a detached worktree and resumes the original checkout.

The [Cloud session workflow](../../.github/workflows/cloud-session.yml) runs both checks in separate fresh containers on relevant branch pushes, on manual runs and after a successful cloud seed run on `main`. Branch builds publish commit tags. Only `main` updates `latest`, so CI selects seeds from the checkout's history. You can run either check locally with the full Git history.

| Command | Checkout and seed |
|---|---|
| `CLOUD_SESSION_CASE=matching mise run cloud-session:verify` | Follow first parents from `HEAD` to the first commit with a published seed. Build that commit with its own seed. |
| `CLOUD_SESSION_CASE=earlier mise run cloud-session:verify` | Build `HEAD` with the first published seed found by following first parents from `HEAD^`. |

Both checks pin the image by commit and compare the restored manifest's `sourceRevision` with that commit. If publication lags behind `HEAD`, the two checks can use the same seed with different checkouts. When a push starts both workflows, the session can begin before the new seed is available. To test that seed, run the Cloud session workflow on the branch after the Cloud seed workflow passes.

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
