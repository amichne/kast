#!/usr/bin/env bash
set -euo pipefail

repo=$(CDPATH='' cd -- "$(dirname -- "$0")/../../.." && pwd -P)
image=kast-portable-tests:local
build=(docker build --file "$repo/packaging/portable.Dockerfile" --tag "$image")
# A Claude cloud session reaches the network only through a TLS-intercepting proxy on loopback.
# The build then shares the host network, uses the proxy, and trusts its CA through a build secret.
# The test run itself stays offline.
proxy=${HTTPS_PROXY:-${https_proxy:-}}
proxy_ca=${KAST_PROXY_CA:-$HOME/.ccr/ca-bundle.crt}
if [[ -n $proxy && -s $proxy_ca ]]; then
  build+=(--network host --build-arg "http_proxy=$proxy" --build-arg "https_proxy=$proxy"
    --secret "id=proxy_ca,src=$proxy_ca")
fi
"${build[@]}" "$repo/packaging"
docker run --rm --network none --read-only --cap-drop ALL --security-opt no-new-privileges \
  --user "$(id -u):$(id -g)" --pids-limit 512 \
  --tmpfs /tmp:rw,exec,mode=1777 \
  --mount "type=bind,source=$repo,target=/src,readonly" \
  --workdir /src "$image"
