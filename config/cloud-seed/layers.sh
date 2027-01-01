# shellcheck shell=bash
# The pinned format 2 images are cold builds. Their Dockerfile order is fixed.
# Derived images can reorder the disjoint Gradle layers, but never serve as a base.
seed_parts=(distribution modules transforms rest)
root_pin=sha256:e4eadfb5373ee6dbd052d281afe49cf4377bdbca58e1d8121ef6526b5699eee0
ubuntu_pin=sha256:9f1072bf9384175c2b056c43c9267dbe786101f7f3706a8b637b662c16e7169a

seed_baseline() {
  case "$CLOUD_SEED_USER" in
    root) echo "$CLOUD_SEED_REPOSITORY@$root_pin" ;;
    ubuntu) echo "$CLOUD_SEED_REPOSITORY@$ubuntu_pin" ;;
    *) return 1 ;;
  esac
}

# Hash the extracted files, not Docker's tar headers. Keep modes, symlink
# targets and file mtimes (IntelliJ library stamps), ignore directory times
# and the uid/gid assigned to the fresh container. Sort NUL-separated paths.
seed_fingerprint() (
  set -eo pipefail
  cd "$1"
  shift
  export LC_ALL=C
  {
    find "$@" -type d -printf '%m %p\0' | sort -z
    find "$@" ! -type d -print0 | sort -z |
      tar --format=gnu --owner=0 --group=0 --numeric-owner --no-recursion --null -cf - -T -
  } | sha256sum | cut -d' ' -f1
)

seed_snapshot() (
  local home=$1 context=$2
  cd "$home"
  shopt -s nullglob
  local transforms=(caches/*/transforms)
  (( ${#transforms[@]} )) || return 1
  mkdir "$context/baseline"
  seed_fingerprint . wrapper > "$context/baseline/distribution"
  seed_fingerprint . caches/modules-2 > "$context/baseline/modules"
  seed_fingerprint . "${transforms[@]}" > "$context/baseline/transforms"
  echo "$CLOUD_SEED_BASELINE" > "$context/baseline/image"
)

# Only changed layers cross the build context. Directory creation time and
# archive ownership are independent of the workspace. Normalize the index
# envelope as well, leaving the exported ZIP bytes untouched.
seed_delta_build() (
  local context=$1 part
  [[ $(<"$context/baseline/image") == "$(seed_baseline)" ]] || { echo "BASELINE_CHANGED" >&2; exit 1; }
  mkdir "$context/delta"
  cd "$context" || return 1
  for part in "${seed_parts[@]}"; do
    if [[ -f baseline/$part.reuse ]]; then
      echo "cloud-seed:build reuse=$part"
      continue
    fi
    echo "cloud-seed:build replace=$part"
    find "layers/$part" -type d -exec touch -d @1 {} +
    tar --format=gnu --sort=name --numeric-owner --owner=0 --group=0 \
      -cf "delta/$part.tar" -C "layers/$part" "${CLOUD_SEED_HOME#/}"
  done
  tar --format=gnu --sort=name --numeric-owner --owner=0 --group=0 --mtime=@1 \
    --transform='s,^seed,opt/kast-cloud-seed,' -cf delta/index.tar seed
)

seed_delta_assemble() (
  local context=$1 layout=$2 expected_revision=$3 part i target_build
  local base
  base=$(seed_baseline)
  cd "$context" || return 1
  [[ $(<baseline/image) == "$base" && $(jq -er .sourceRevision seed/manifest.json) == "$expected_revision" ]] || return 1
  target_build=$(jq -er .kastCommit seed/manifest.json)
  local -a args=(image mod "$layout:base" --create "$layout:update"
    --label "org.opencontainers.image.revision=$expected_revision" --label "io.github.amichne.kast.seed.kast-commit=$target_build")
  for i in "${!seed_parts[@]}"; do
    part=${seed_parts[i]}
    [[ -f baseline/$part.reuse ]] && continue
    args+=(--layer-rm-index "$i" --layer-add "tar=delta/$part.tar")
  done
  args+=(--layer-rm-index 4 --layer-add tar=delta/index.tar)
  regctl "${args[@]}"
)
