# Cloud seed image: files only, never run. `kast-cloud-seed produce` writes the build context: a
# Gradle home split into layers that a session downloads in parallel, and the exported index with
# its manifest. Restore extracts only the labeled Gradle subtree and index payload.
# The labels let `kast-cloud-seed restore` refuse a seed made for other paths before any layer download.
FROM scratch
COPY layers/distribution/ /
COPY layers/modules/ /
COPY layers/transforms/ /
COPY layers/rest/ /
# Keep the portable index last. The format 2 restore-index command downloads only this layer.
COPY seed/ /opt/kast-cloud-seed/

ARG REVISION
ARG KAST_COMMIT
ARG SEED_HOME
ARG SEED_STORE
ARG SEED_GRADLE_HOME
ARG SEED_FORMAT
LABEL org.opencontainers.image.source=https://github.com/amichne/kast \
      org.opencontainers.image.revision=$REVISION \
      io.github.amichne.kast.seed.kast-commit=$KAST_COMMIT \
      io.github.amichne.kast.seed.home=$SEED_HOME \
      io.github.amichne.kast.seed.store=$SEED_STORE \
      io.github.amichne.kast.seed.gradle-home=$SEED_GRADLE_HOME \
      io.github.amichne.kast.seed.format=$SEED_FORMAT
