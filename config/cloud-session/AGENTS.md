---
type: Engineering Guide
title: "Linux development sessions"
description: "Read before preparing a Linux workspace, giving it remote access, or changing its setup or image."
resource: "repo://config/cloud-session"
tags: [kast, navigation]
timestamp: "2026-12-31T23:30:00Z"
source_revision: c0c122b95589164ac2e409edbcdda92f5ff72536
code_sources:
  - path: .agents/resume
  - path: .agents/setup
  - path: .devcontainer/devcontainer.json
  - path: .github/workflows/dev-image.yml
  - path: config/ci/tasks/cloud-session.toml
  - path: config/cloud-session/access
  - path: config/cloud-session/environment
  - path: config/cloud-session/image
  - path: config/cloud-session/kast-cloud-tools
  - path: config/cloud-session/setup
  - path: config/cloud-session/verify
---

# Linux development sessions

## Scope

Use Ubuntu 24.04 x86-64. The [image](Dockerfile) holds tools. Each session starts from a published baseline of Kast, which holds Gradle state and an index. Keep checkouts, worktrees and sign-ins outside both.

## Set up

- Run `.agents/setup` as the development user with `sudo`, in a dedicated home. A Claude cloud session runs `config/cloud-session/setup`. Run setup again after a pin changes or a tool is missing. `.agents/resume` only checks.
- Set `DEV_BASELINE` to `auto`, `required` or `off`, and `DEV_PROFILE` to `thin` (2 CPUs, 8 GiB), `standard` (4 CPUs, 16 GiB) or `evaluation` (8 CPUs, 32 GiB).
- Set `KAST_WORKSPACE_PREPARATION_WAIT=indefinite` when the provider has no deadline. Keep `GRADLE_USER_HOME` unset.
- A baseline works only in the home directories that `.github/workflows/kast-baseline.yml` lists. Elsewhere, `auto` starts cold and `required` fails.
- `CLOUD_SESSION_BASELINE` selects `latest` or `pinned`. The setup takes the digest that the `latest` tag names, and uses the pin of `kast-baseline.json` when the registry does not answer. Keep `pinned` in the checks of a branch, so that each commit gives one result.
- `CLOUD_SESSION_AGENT` names the agent that gets the Kast plugin. The setup of a Claude cloud session selects `claude`. The session hook of the plugin starts the Host with each session. A step that replaces the settings of Claude must run before the setup.
- Keep the whole setup script of a Claude environment below five minutes. Claude [caches the result](https://code.claude.com/docs/en/claude-code-on-the-web) only of a setup that ends in roughly that time. After a longer one, each new session runs the setup again. `/tmp/env-manager.log` holds the start and end of the script.
- Besides the package registries, the network policy must allow `mise-versions.jdx.dev`, `mise-java.jdx.dev`, `dl.google.com`, `tuf-repo-cdn.sigstore.dev`, `deb.debian.org`, `ghcr.io` and `pkg-containers.githubusercontent.com`.
- A container rebuild can replace the home. Save work first. Keep sibling worktrees under `/workspaces` in Codespaces.

## Memory

- All commands of a Claude session share one limit, below the machine's memory: 13.4 GiB on the 16 GiB machine. `free` shows the machine. Read the limit in `memory.limit_in_bytes` of the memory control group that `/proc/self/cgroup` names.
- Setup writes the Gradle limit of the profile between `# Kast memory limit` lines in `~/.gradle/gradle.properties`. Without those lines, each Gradle daemon takes the larger default of `gradle.properties`. Run setup again before a build.
- In a Claude session, `./gradlew` and the Gradle import of Kast use one daemon. Setup writes the locale, the trust store and the link `~/.local/share/kast-tools/gradle-java` into `~/.gradle/gradle.properties`. The link names the Java of the import. That file is an input of the imported model, so change the link and not the file: after a change of its bytes, each new session imports the build again. A command with `-Dorg.gradle.jvmargs` or `-Dorg.gradle.java.home` starts a second daemon.
- An idle Gradle daemon keeps the memory of its largest build. Run `./gradlew --stop` before work that needs the memory, such as many Host queries at once.

## Trust boundaries

- The dev container is privileged for nested Docker. Use it only with trusted code on an isolated host.
- Sign in after creation. Keep credentials in private user storage. Never put home directories, agent state, key files, pairing codes or other secrets in a commit, a prebuild or an image input.
- Give an untrusted reviewer a separate container with only a read-only mount of a `git clone --no-local` at the commit. Give it no implementation mount and no credentials. A detached worktree shares Git metadata, so it is not a boundary.
- For a trusted review, use a detached worktree and `codex --sandbox read-only --ask-for-approval never`. Compare `git status --porcelain` of the implementation before and after.
- Enter a remote-control pairing code only in a trusted client.
- Use `config/cloud-session/access connect` only with a tailnet whose rules let only the intended client use SSH as the development user. That account has `sudo`. Only `connect` can enroll a machine. Open no public listener or port.
- Pass an auth key as a private, one-time key file, or on standard input: `printf '%s' "$TS_AUTHKEY" | env -u TS_AUTHKEY config/cloud-session/access connect /dev/stdin`. Then run `unset TS_AUTHKEY`.
- Keep `/var/lib/kast-tailnet` private to one workspace. It holds the identity of the node.
- To disconnect, run `rm -f ~/.local/state/kast-tailnet-enabled` and `sudo tailscale --socket=/var/lib/kast-tailnet/socket logout`. `rex server stop` ends all its sessions, so save work first.
- Send no synthetic activity to prevent a suspension.

## Change the setup or the image

- Commit first. `mise run dev-image:build` uses only the allowlist in [image](image). Never add a home or a working tree to it.
- Run `mise run cloud-session:verify`. For the image, set `DEV_IMAGE=ghcr.io/amichne/kast-dev:$(git rev-parse HEAD) DEV_BASELINE=auto`. For a cold run, set `DEV_BASELINE=off`.
- The Cloud session workflow runs on `main` after each Developer release and each new baseline, with `CLOUD_SESSION_BASELINE=latest`. A failure there can come from the newest Kast build, the newest baseline or the setup. The log names the digest.
- Only a passing build of `main` promotes the image digest.
