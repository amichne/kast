# shellcheck shell=bash disable=SC2034
# Facts of the Claude cloud session that a seed must match, and the container that stands in for it.
# The cloud tasks in config/ci/tasks/cloud-seed.toml source this file.
#
# A cloud session is Ubuntu 24.04 on x86-64, runs as root with HOME=/root, and clones the repository
# to /home/user/<repository name>. The index records the absolute paths of Kast's store and Gradle
# home, which are under HOME, so the seed is made with the same HOME. The checkout path is not part
# of the seed: a session indexes the files of its fresh clone again in any case.
CLOUD_SEED_BASE=mirror.gcr.io/library/ubuntu:24.04@sha256:b7521181b30c566b297c6b60a0a59124213353c05552c67c76285ffef2866486
# The name of the repository: on GitHub Actions from GITHUB_REPOSITORY, else from the origin URL,
# else from the checkout directory.
cloud_seed_repository_name() {
  local name=${GITHUB_REPOSITORY:-$(git remote get-url origin 2>/dev/null || git rev-parse --show-toplevel)}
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
# A branch other than main also tags its newest seed, unverified, so its next push starts from it.
# main starts only from the verified latest seed.
cloud_seed_branch_tag() {
  local branch=${GITHUB_REF_NAME:-$(git rev-parse --abbrev-ref HEAD)}
  [[ $branch != main && $branch != HEAD ]] || return 0
  printf '%s:branch-%s\n' "$CLOUD_SEED_REPOSITORY" "$(printf '%s' "$branch" | tr -c 'A-Za-z0-9_.-' '-' | cut -c1-120)"
}

# The registry can fail an upload part way, for example with "unknown blob". Another push sends only
# the layers that the registry lacks, so a failed push is tried again: 3 attempts, 30 seconds apart.
cloud_seed_push() {
  local image=$1 attempt
  for attempt in 1 2 3; do
    docker push "$image" && return 0
    ((attempt < 3)) || break
    echo "PUSH_RETRY: pushing $image failed on attempt $attempt of 3; trying again in 30 seconds" >&2
    sleep 30
  done
  echo "PUSH_FAILED: the registry did not accept $image in 3 attempts" >&2
  return 1
}

# Prints the seed of the nearest first-parent ancestor of HEAD (HEAD itself excluded) among the last
# 200 commits, or nothing. The registry's tag list is read once, anonymously, as a session reads it.
cloud_seed_ancestor() {
  local token tags commit
  token=$(curl -fsSL "https://ghcr.io/token?scope=repository:${CLOUD_SEED_REPOSITORY#ghcr.io/}:pull" | jq -er .token) || return 0
  tags=$(curl -fsSL -H "Authorization: Bearer $token" \
    "https://ghcr.io/v2/${CLOUD_SEED_REPOSITORY#ghcr.io/}/tags/list?n=10000" | jq -r '.tags[]?') || return 0
  while read -r commit; do
    if grep -qx "$commit" <<<"$tags"; then
      printf '%s:%s\n' "$CLOUD_SEED_REPOSITORY" "$commit"
      return 0
    fi
  done < <(git rev-list --first-parent --max-count=200 HEAD~1 2>/dev/null)
}
