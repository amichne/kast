# Development image: build a Kast checkout of the same commit with Gradle and no network.
# Build it with `mise run dev-image:build`; docs/development.md describes the image.
# The build context is `git archive` of one commit, so the image corresponds to that commit.
# The base is packaging/cloud's Debian pin, read through Google's Docker Hub mirror.

# mise installs the JDK and uv that the checkout's mise.toml pins. Only those reach the image.
FROM mirror.gcr.io/library/debian:13.6-slim@sha256:d7e12182ce18b85b93007c1dedf31f2d29e01ccf3182cc4017c709b6259bc132 AS tools
COPY --from=ghcr.io/jdx/mise:2026.12.3@sha256:84ae3892bf31428dc0b825051af7da14b16b72c997bfc7cf72646764e2fe9d0b \
    /usr/local/bin/mise /usr/local/bin/mise
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates \
    && rm -rf /var/lib/apt/lists/*
ENV MISE_DATA_DIR=/opt/mise MISE_CACHE_DIR=/tmp/mise-cache MISE_TRUSTED_CONFIG_PATHS=/kast
WORKDIR /kast
COPY mise.toml ./
RUN mise install java uv && mv "$(mise where java)" /opt/jdk && mv "$(mise which uv)" /opt/uv

FROM mirror.gcr.io/library/debian:13.6-slim@sha256:d7e12182ce18b85b93007c1dedf31f2d29e01ccf3182cc4017c709b6259bc132
# Kast's Gradle configuration calls git and requires uv on PATH; its public query checks call python3.
RUN apt-get update && apt-get install -y --no-install-recommends git python3 \
    && rm -rf /var/lib/apt/lists/*
COPY --from=tools /opt/jdk /opt/jdk
COPY --from=tools /opt/uv /usr/local/bin/uv
COPY config/dev-image/kast-dev-build /usr/local/bin/kast-dev-build
COPY config/dev-image/test-runtime.init.gradle.kts /usr/local/share/kast-dev/test-runtime.init.gradle.kts
RUN useradd --uid 10001 --create-home kast \
    && mkdir /opt/gradle-ro-dep-cache && chown kast:kast /opt/gradle-ro-dep-cache
USER kast
ENV JAVA_HOME=/opt/jdk \
    PATH=/opt/jdk/bin:$PATH \
    GRADLE_USER_HOME=/home/kast/.gradle \
    GRADLE_RO_DEP_CACHE=/opt/gradle-ro-dep-cache
COPY --chown=kast:kast config/dev-image/gradle.properties /home/kast/.gradle/gradle.properties

# The wrapper downloads its pinned distribution, checks the recorded SHA-256, and unpacks it.
RUN --mount=type=bind,source=gradlew,target=/tmp/wrapper/gradlew \
    --mount=type=bind,source=gradle/wrapper,target=/tmp/wrapper/gradle/wrapper \
    cd /tmp && /tmp/wrapper/gradlew --version \
    && find "$GRADLE_USER_HOME" -mindepth 1 -maxdepth 1 ! -name wrapper ! -name gradle.properties -exec rm -rf {} +

# Build this commit once, then publish its module cache as Gradle's read-only dependency cache.
# Only the wrapper and the properties stay in GRADLE_USER_HOME. Task outputs, transforms, the
# build cache, and the configuration cache are not part of the image.
RUN --mount=type=bind,target=/mnt/kast \
    tar -C /mnt/kast -c . | kast-dev-build \
    && mv "$GRADLE_USER_HOME/caches/modules-2" "$GRADLE_RO_DEP_CACHE/modules-2" \
    && find "$GRADLE_RO_DEP_CACHE" \( -name '*.lock' -o -name gc.properties \) -delete \
    && chmod -R a-w "$GRADLE_RO_DEP_CACHE" \
    && find "$GRADLE_USER_HOME" -mindepth 1 -maxdepth 1 ! -name wrapper ! -name gradle.properties -exec rm -rf {} +

ARG REVISION
LABEL org.opencontainers.image.source=https://github.com/amichne/kast \
      org.opencontainers.image.revision=$REVISION
WORKDIR /home/kast
