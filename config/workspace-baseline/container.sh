# shellcheck shell=bash
# shellcheck disable=SC2034,SC2154 # `consumer` reads and defines these names.
# The Linux machine of `consumer`: the clean container of packaging/workspace-tools.Dockerfile.
home=${BASELINE_HOME:-/root}
user=${BASELINE_USER:-root}
produced=/var/tmp/kast-baseline/$(basename "$source")
restored=/home/user/$(basename "$source")
shared=/mnt/shared

# tools builds the image kast-tools, with Kast and none of the code of the caller.
tools() {
  local root image=()
  root=$(cd "$here/../.." && pwd -P)
  if [[ -n ${KAST_PRODUCT:-} ]]; then
    image=(--build-context "product=$(cd "$KAST_PRODUCT" && pwd -P)")
  else
    image=(--build-arg "KAST_BUILD=${KAST_BUILD:?MISSING_ENV: KAST_BUILD}")
  fi
  image+=(--build-arg "KAST_USER=$user" --build-arg "KAST_HOME=$home" --build-arg "KAST_PACKAGES=${BASELINE_PACKAGES:-}")
  for attempt in 1 2 3; do
    docker build --quiet --platform linux/amd64 --file "$root/packaging/workspace-tools.Dockerfile" --tag kast-tools \
      "${image[@]}" "$root" && break
    (( attempt < 3 )) || { echo "TOOLS_IMAGE_FAILED: no Kast container after 3 attempts" >&2; exit 1; }
    sleep 30
  done
}

# start CHECKOUT DIRECTORY MODE runs the tools image, copies the source to CHECKOUT, and shows DIRECTORY as $shared.
start() {
  local checkout=$1 directory=$2 mode=$3
  tools
  container=$(docker run --detach --init --user root --volume "$source:/mnt/source:ro" \
    --volume "$directory:$shared:$mode" kast-tools sleep infinity)
  trap 'docker rm --force --volumes "$container" >/dev/null' EXIT
  # shellcheck disable=SC2016 # The container expands these.
  docker exec "$container" bash -euo pipefail -c '
    mkdir -p "$(dirname "$1")"
    cp -a /mnt/source "$1"
    chown -R "$2:" "$1"' start "$checkout" "$user"
  [[ $mode == ro ]] || docker exec "$container" chown "$user:" "$shared"
}

# start_prepared LAYOUT makes an image that already holds the checkout, its Gradle files and its index. Then it starts a
# container of that image without a network.
start_prepared() {
  local layout=$1
  tools
  docker build --quiet --platform linux/amd64 --tag kast-prepared --build-context "layout=$layout" \
    --build-arg "CHECKOUT=$restored" --build-arg "WORKSPACE=$restored/${BASELINE_DIRECTORY:-.}" \
    --build-arg "REFERENCE=oci:$shared${BASELINE_DIGEST:+@$BASELINE_DIGEST}" --build-arg "OWNER=$user" \
    --file - "$source" <<DOCKERFILE
FROM kast-tools
ARG CHECKOUT WORKSPACE REFERENCE OWNER
COPY --chown=\${OWNER} . \${CHECKOUT}
RUN --mount=type=bind,from=layout,target=$shared \\
  kast workspace prepare --workspace "\${WORKSPACE}" --from "\${REFERENCE}" --baseline required && kast stop --all
DOCKERFILE
  container=$(docker run --detach --init --user root --network none kast-prepared sleep infinity)
  trap 'docker rm --force --volumes "$container" >/dev/null' EXIT
}

# run COMMAND... executes as the consumer, with the variables that the tools image sets and those that `passed` names.
run() {
  local name options=()
  # docker reads the value of a variable that has no value here, so no value is in a command line.
  for name in ${passed[@]+"${passed[@]}"}; do options+=(--env "$name"); done
  docker exec --user "$user" --workdir "$home" ${options[@]+"${options[@]}"} "$container" "$@"
}

disconnect() {
  docker network disconnect bridge "$container"
}

# release ends the machine and leaves a layout that the caller can read, because Kast writes for its own user.
release() {
  docker exec "$container" chmod -R a+rX "$shared/layout"
  docker rm --force --volumes "$container" >/dev/null
  trap - EXIT
}
