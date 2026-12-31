# shellcheck shell=bash disable=SC2034
# Preserve the original tag for Claude. A second build has matching absolute
# paths for the Ubuntu user of the development image. Changing ownership alone
# cannot relocate the Gradle transforms that IntelliJ indexed.
if [[ -z ${CLOUD_SEED_USER:-} ]]; then
  CLOUD_SEED_USER=root
  if [[ ${HOME:-} == /home/ubuntu ]]; then CLOUD_SEED_USER=ubuntu; fi
fi
case "$CLOUD_SEED_USER" in
  root) CLOUD_SEED_HOME=/root; CLOUD_SEED_SUFFIX= ;;
  ubuntu) CLOUD_SEED_HOME=/home/ubuntu; CLOUD_SEED_SUFFIX=-ubuntu ;;
  *) echo "SEED_LAYOUT_UNSUPPORTED: expected root or ubuntu" >&2; return 2 ;;
esac
CLOUD_SEED_BASE=mirror.gcr.io/library/ubuntu:24.04@sha256:b7521181b30c566b297c6b60a0a59124213353c05552c67c76285ffef2866486
# The name of the repository: on GitHub Actions from GITHUB_REPOSITORY, else from the origin URL,
# else from the checkout directory.
cloud_seed_repository_name() {
  local name=${GITHUB_REPOSITORY:-$(git remote get-url origin 2>/dev/null || git rev-parse --show-toplevel 2>/dev/null || pwd)}
  name=${name%/}
  name=${name%.git}
  printf '%s\n' "${name##*[/:]}"
}
# verify clones where a session clones. produce prepares at another path on purpose, so each
# verification also proves that the seed does not depend on the checkout path.
CLOUD_SEED_SESSION_CHECKOUT=/home/user/$(cloud_seed_repository_name)
CLOUD_SEED_PRODUCE_CHECKOUT=/var/tmp/kast-cloud-seed/$(cloud_seed_repository_name)
CLOUD_SEED_HOST_HEAP_MIB=6144
CLOUD_SEED_REPOSITORY=ghcr.io/amichne/kast-cloud-seed

# The registry can fail an upload part way, for example with "unknown blob". Another push sends only
# the layers that the registry lacks, so a failed push is tried again: 3 attempts, 30 seconds apart.
cloud_seed_push() {
  local image=$1 attempt
  shift
  if (( $# == 0 )); then set -- docker push "$image"; fi
  for attempt in 1 2 3; do
    "$@" && return 0
    ((attempt < 3)) || break
    echo "PUSH_RETRY: pushing $image failed on attempt $attempt of 3; trying again in 30 seconds" >&2
    sleep 30
  done
  echo "PUSH_FAILED: the registry did not accept $image in 3 attempts" >&2
  return 1
}

# Print the exact bytes of a manifest. ghcr.io sometimes does not know a manifest that it has, also just after the push
# that created it, so a failed read is an answer only after it repeats.
cloud_seed_manifest() {
  local delay
  for delay in 1 2 4 ''; do
    regctl manifest get "$1" --format raw-body && return 0
    [[ -n $delay ]] || return 1
    echo "READ_RETRY: the registry did not show $1; trying again in $delay seconds" >&2
    sleep "$delay"
  done
}

# Pin the verified tools image independently of the two Gradle manifests.
# A release can change the toolchain before a matching image is published.
cloud_seed_container_base() {
  local candidate=ghcr.io/amichne/kast-dev@sha256:8e3bd9c56147c6b31f574834846117d704eac8842be4567d0723a9994cbd3f4f
  local expected actual
  expected=$(config/cloud-session/image key) || return 1
  if docker pull --platform linux/amd64 "$candidate" >&2 &&
      actual=$(docker image inspect "$candidate" | jq -er '.[0].Config.Labels["io.kast.inputs"]') &&
      [[ $actual == "$expected" ]]; then
    echo "$candidate"
  else
    echo "cloud-seed: no matching development image available, installing on Ubuntu" >&2
    echo "$CLOUD_SEED_BASE"
  fi
}

# Both arms start with an empty store. Only OS installation and preparing
# writable mount points need privilege. The actual seed operations run as
# the target user and cannot write to the read-only host checkout.
cloud_seed_container() {
  local checkout=$1 base
  shift
  base=$(cloud_seed_container_base)
  echo "cloud-seed:container base=$base"
  # Run setup without inheriting the development image's Ubuntu user profile.
  # The target user's tools step restores its own PATH and checks the pins.
  container=$(docker run --detach --init --platform linux/amd64 --volume "$PWD:/mnt/kast:ro" \
    --user root --workdir / --env HOME=/root --env BASH_ENV= --env DEV_START_DOCKER=0 \
    --env PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
    --env "CHECKOUT=$checkout" --env "CLOUD_SEED_USER=$CLOUD_SEED_USER" \
    --env "KAST_HOST_MAX_HEAP_MIB=$CLOUD_SEED_HOST_HEAP_MIB" "$@" "$base" sleep infinity)
  trap 'docker rm --force "$container" >/dev/null' EXIT
  docker exec "$container" bash -euo pipefail -c '
    /mnt/kast/config/cloud-session/environment packages
    mkdir -p "$(dirname "$CHECKOUT")"
    git config --global --add safe.directory /mnt/kast
    git config --global --add safe.directory /mnt/kast/.git
    git clone --quiet --no-local /mnt/kast "$CHECKOUT"
    chown -R "$CLOUD_SEED_USER" "$CHECKOUT"
    if [[ -d /out ]]; then chown "$CLOUD_SEED_USER" /out; fi'
  # The image's /tmp may contain npm scratch files owned by the image builder.
  docker exec --user "$CLOUD_SEED_USER" --env "HOME=$CLOUD_SEED_HOME" "$container" bash -euo pipefail -c '
    RUNNER_TEMP=$(mktemp -d)
    export RUNNER_TEMP
    "$CHECKOUT/config/cloud-session/environment" tools'
}

cloud_seed_exec() {
  docker exec --user "$CLOUD_SEED_USER" --env "HOME=$CLOUD_SEED_HOME" "$container" bash -euo pipefail -c '
    source "$HOME/.config/kast/environment.sh"
    exec "$CHECKOUT/config/cloud-seed/kast-cloud-seed" "$@"' seed "$@"
}
