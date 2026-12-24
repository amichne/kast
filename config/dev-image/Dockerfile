# Development image: build a Kast checkout of the same commit with Gradle and no network.
# Build it with `mise run dev-image:build`; docs/development.md describes the image.
# The build context is `git archive` of one commit, so the image corresponds to that commit.
# The base is packaging/cloud's Debian pin, read through Google's Docker Hub mirror.
#
# The layers are ordered by how often their inputs change, so a build that reuses the previous
# image's cache, and a pull of the new image, repeat only the layers after the first change:
# system packages, JDK and uv, installed Kast, Gradle distribution, dependencies (build
# definition), build outputs (all source), and the Host index (all source).

# mise installs the JDK and uv that the checkout's mise.toml pins, and rejects a file whose
# checksum differs from mise.lock. Only those reach the image.
FROM mirror.gcr.io/library/debian:13.6-slim@sha256:d7e12182ce18b85b93007c1dedf31f2d29e01ccf3182cc4017c709b6259bc132 AS tools
COPY --from=ghcr.io/jdx/mise:2026.12.3@sha256:84ae3892bf31428dc0b825051af7da14b16b72c997bfc7cf72646764e2fe9d0b \
    /usr/local/bin/mise /usr/local/bin/mise
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates \
    && rm -rf /var/lib/apt/lists/*
ENV MISE_DATA_DIR=/opt/mise MISE_CACHE_DIR=/tmp/mise-cache MISE_TRUSTED_CONFIG_PATHS=/kast
WORKDIR /kast
COPY mise.toml mise.lock ./
RUN mise install --locked java uv && mv "$(mise where java)" /opt/jdk && mv "$(mise which uv)" /opt/uv

# The build definition: the files that Gradle reads to configure the build and resolve its
# dependencies. Only these reach the dependency layer, so a source change reuses that layer.
# BuildKit keys the layer on these files' content, not their modification times.
# Keep this list equal to the build-input paths in .github/workflows/dev-image.yml.
FROM mirror.gcr.io/library/debian:13.6-slim@sha256:d7e12182ce18b85b93007c1dedf31f2d29e01ccf3182cc4017c709b6259bc132 AS build-definition
RUN --mount=type=bind,target=/mnt/kast \
    mkdir /build-definition && cd /mnt/kast \
    && find . -type f \( -path './gradle/*' -o -path './build-logic/*' -o -path './buildSrc/*' \
        -o -name '*.gradle.kts' -o -path ./gradlew -o -path ./gradle.properties -o -path ./.python-version \
        -o -path ./config/ci/semantic-fixture-tasks.txt \) -print0 \
    | tar --null -T - -c | tar -C /build-definition -x

FROM mirror.gcr.io/library/debian:13.6-slim@sha256:d7e12182ce18b85b93007c1dedf31f2d29e01ccf3182cc4017c709b6259bc132
# Kast's Gradle configuration calls git and requires uv on PATH; its public query checks call python3.
# The installer downloads with curl, and tini reaps the Host's processes in the index step.
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates curl git procps python3 tini xz-utils \
    && rm -rf /var/lib/apt/lists/*
# An image layer keeps whole-second modification times, and the IDE indexes again any file whose
# time differs from its index's record. Each layer that writes files the Host can see therefore
# truncates their times to whole seconds before the Host records its index.
COPY config/dev-image/kast-dev-seconds /usr/local/bin/
COPY --from=tools /opt/jdk /opt/jdk
COPY --from=tools /opt/uv /usr/local/bin/uv
RUN kast-dev-seconds /opt/jdk /usr/local/bin/uv \
    && useradd --uid 10001 --create-home kast \
    && mkdir /opt/gradle-ro-dep-cache && chown kast:kast /opt/gradle-ro-dep-cache
USER kast
# Kast rejects every KAST_ variable that is not one of its settings, so the image's own variables
# start with DEV_IMAGE_.
ENV JAVA_HOME=/opt/jdk \
    PATH=/home/kast/.local/bin:/opt/jdk/bin:$PATH \
    GRADLE_USER_HOME=/home/kast/.gradle \
    GRADLE_RO_DEP_CACHE=/opt/gradle-ro-dep-cache \
    DEV_IMAGE_CHECKOUT=/home/kast/kast \
    DEV_IMAGE_SETTLED=/home/kast/.local/share/kast-dev/settled-tasks \
    KAST_GRADLE_IMPORT_VARIABLES=GRADLE_RO_DEP_CACHE \
    KAST_HOST_MAX_HEAP_MIB=4096
COPY --chown=kast:kast config/dev-image/gradle.properties /home/kast/.gradle/gradle.properties

# The installed Kast changes less often than the source, so its layer comes before the build.
# Raise DEV_IMAGE_KAST_RELEASE to a newer stable release to update it.
ARG DEV_IMAGE_KAST_RELEASE=0.55.2
RUN --mount=type=bind,source=install.sh,target=/tmp/install.sh \
    bash /tmp/install.sh --version "$DEV_IMAGE_KAST_RELEASE" \
    && kast --version \
    && kast-dev-seconds /home/kast

# The wrapper downloads its pinned distribution, checks the recorded SHA-256, and unpacks it.
RUN --mount=type=bind,source=gradlew,target=/tmp/wrapper/gradlew \
    --mount=type=bind,source=gradle/wrapper,target=/tmp/wrapper/gradle/wrapper \
    cd /tmp && /tmp/wrapper/gradlew --version \
    && find "$GRADLE_USER_HOME" -mindepth 1 -maxdepth 1 ! -name wrapper ! -name gradle.properties -exec rm -rf {} + \
    && kast-dev-seconds /home/kast

# Each command is copied just before the first layer that runs it, so a change to one command
# repeats only the layers from its own on.
COPY config/dev-image/kast-dev-build /usr/local/bin/
COPY config/dev-image/dev-image.init.gradle.kts /usr/local/share/kast-dev/dev-image.init.gradle.kts

# Resolve every dependency from the build definition alone, then publish the module cache as
# Gradle's read-only dependency cache. Artifact transforms, such as the unpacked IntelliJ
# platform, record the path of their input, so they are made again from the read-only cache, as
# a container finds it. This layer also holds the compiled build logic and GRADLE_USER_HOME's
# transformed artifacts.
RUN --mount=type=bind,from=build-definition,source=/build-definition,target=/mnt/kast \
    tar -C /mnt/kast -c . | kast-dev-build dependencies \
    && mv "$GRADLE_USER_HOME/caches/modules-2" "$GRADLE_RO_DEP_CACHE/modules-2" \
    && find "$GRADLE_RO_DEP_CACHE" \( -name '*.lock' -o -name gc.properties \) -delete \
    && chmod -R a-w "$GRADLE_RO_DEP_CACHE" \
    && rm -rf "$GRADLE_USER_HOME"/caches/*/transforms \
    && tar -C /mnt/kast -c . | kast-dev-build dependencies --offline \
    && rm -rf "$GRADLE_USER_HOME/daemon" "$GRADLE_USER_HOME/caches/build-cache-1" \
    && kast-dev-seconds /home/kast "$GRADLE_RO_DEP_CACHE"

COPY config/dev-image/kast-dev-check /usr/local/bin/

# Build this commit offline at the fixed checkout path, so a dependency that the layer above left
# out stops the image build and Gradle names it. The checkout keeps its build outputs, Kotlin
# incremental caches and configuration cache. The build cache only duplicates the checkout's
# outputs, so it is removed in the layer that writes it. kast-dev-check then rebuilds the
# unchanged tree and records the tasks that still run as the settled set.
RUN --mount=type=bind,target=/mnt/kast \
    tar -C /mnt/kast -c . | kast-dev-build build --offline \
    && tar -C /mnt/kast -c . | kast-dev-check record \
    && rm -rf "$GRADLE_USER_HOME/daemon" "$GRADLE_USER_HOME/caches/build-cache-1" \
    && kast-dev-seconds /home/kast

COPY config/dev-image/kast-dev-index /usr/local/bin/

# Start a Host on the checkout, wait until it answers a compiler query, and stop it with a settled
# stop. The image keeps the Host's index and Gradle model, so a container's Host starts without
# indexing the checkout again. kast-dev-index empties the Host's log and removes the sockets
# and lock files that outlive its processes.
RUN tini -s -- kast-dev-index record \
    && rm -rf "$GRADLE_USER_HOME/daemon" "$GRADLE_USER_HOME/caches/build-cache-1" \
    && kast-dev-seconds /home/kast

ARG REVISION
LABEL org.opencontainers.image.source=https://github.com/amichne/kast \
      org.opencontainers.image.revision=$REVISION \
      io.github.amichne.kast.version=$DEV_IMAGE_KAST_RELEASE
WORKDIR /home/kast/kast
