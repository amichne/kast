# syntax=docker/dockerfile:1
ARG DEV_IMAGE=ghcr.io/amichne/kast-dev:latest
# dotfiles-shell 4798e20279dae9fe7ce51c32ec29fd90bf1e7629, Linux x86-64.
FROM ghcr.io/amichne/dotfiles-shell@sha256:91f5776c4bd8ac1b068adebb22ee867d04e827f96c5eb7d79a79bd527cc09d15 AS shell
FROM ${DEV_IMAGE} AS workspace
USER root
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates curl procps tini xz-utils \
    && rm -rf /var/lib/apt/lists/*
COPY --from=ghcr.io/jdx/mise:2026.12.3@sha256:84ae3892bf31428dc0b825051af7da14b16b72c997bfc7cf72646764e2fe9d0b \
    /usr/local/bin/mise /usr/local/bin/mise
USER kast
ENV HOME=/home/kast \
    PATH=/home/kast/.local/bin:$PATH:/home/kast/.local/share/mise/shims \
    MISE_TRUSTED_CONFIG_PATHS=/home/kast/kast
WORKDIR /home/kast/kast
# Bind only the files needed for each step. No caller HOME, Git configuration or credentials.
RUN --mount=type=bind,source=mise.toml,target=mise.toml \
    mise link "java@$(python3 -c 'import tomllib; print(tomllib.load(open("mise.toml","rb"))["tools"]["java"])')" /opt/jdk \
    && mise link "uv@$(python3 -c 'import tomllib; print(tomllib.load(open("mise.toml","rb"))["tools"]["uv"])')" /usr/local \
    && mise install node go jq && mise reshim && rm -rf "$HOME/.cache/mise"
ARG PRODUCT
RUN --mount=type=bind,source=install.sh,target=install.sh \
    bash install.sh --commit "$PRODUCT" --json

# Reuse the published Nix layers by digest. Move only the command links aside for
# Debian's /bin symlink. The Debian root supplies the managed runtime's ELF loader.
FROM shell
USER root
WORKDIR /
RUN mkdir -p /opt/dotfiles && mv /bin /opt/dotfiles/bin
COPY --link --from=workspace / /
USER kast
WORKDIR /home/kast/kast
ENV HOME=/home/kast JAVA_HOME=/opt/jdk \
    PATH=/home/kast/.local/bin:/opt/jdk/bin:/usr/local/bin:/usr/bin:/bin:/home/kast/.local/share/mise/shims:/opt/dotfiles/bin \
    GRADLE_USER_HOME=/home/kast/.gradle GRADLE_RO_DEP_CACHE=/opt/gradle-ro-dep-cache \
    MISE_TRUSTED_CONFIG_PATHS=/home/kast/kast \
    KAST_GRADLE_IMPORT_VARIABLES=GRADLE_RO_DEP_CACHE KAST_HOST_MAX_HEAP_MIB=4096
ARG REVISION
ARG PRODUCT
COPY --chmod=755 config/dev-image/kast-dev-start /usr/local/bin/
COPY packaging/cloud/verify-kast.py config/dev-image/check-stopped /usr/local/share/kast-dev/
ARG MAIN_BASE
RUN --mount=type=bind,source=source.bundle,target=/tmp/source.bundle \
    git init -q && git fetch --no-tags /tmp/source.bundle HEAD \
    && test "$(git rev-parse FETCH_HEAD)" = "$REVISION" \
    && git switch --detach "$REVISION" \
    && git remote add origin https://github.com/amichne/kast.git \
    && git merge-base --is-ancestor "$MAIN_BASE" HEAD \
    && git update-ref refs/remotes/origin/main "$MAIN_BASE"
RUN --mount=type=tmpfs,target=/tmp \
    uv run --locked --script .github/scripts/ci/fast_checks.py --help \
    && ./gradlew --offline --no-daemon --init-script /usr/local/share/kast-dev/test-runtime.init.gradle.kts \
       assemble testClasses resolveTestRuntimeClasspath \
    && tini -s -- kast-dev-start kast stop --workspace "$PWD" --json \
    && ./gradlew --stop && bash /usr/local/share/kast-dev/check-stopped \
    && rm -rf "$HOME/.local/share/kast/installation/state/run" "$HOME/.local/share/kast/installation/state/broker" \
    && rm -rf "$GRADLE_USER_HOME/daemon" "$HOME/.local/share/kast-workspaces/containers/"*/state/log/*

LABEL org.opencontainers.image.source=https://github.com/amichne/kast \
      org.opencontainers.image.revision=$REVISION \
      io.github.amichne.kast.product-revision=$PRODUCT
ENTRYPOINT ["/usr/bin/tini", "--", "kast-dev-start"]
CMD ["bash"]
