#!/usr/bin/env bash
# Run the locked Mintlify CLI against docs/public, for example `mint.sh validate`.
#
# Exit 2 with MINTLIFY_NOT_INSTALLED when `mise run docs:mintlify-install` has not run.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
mint="$root/.github/tools/mintlify/node_modules/.bin/mint"
if [ ! -x "$mint" ]; then
  echo "MINTLIFY_NOT_INSTALLED: $mint is missing; run 'mise run docs:mintlify-install'" >&2
  exit 2
fi
# Node's built-in fetch ignores HTTPS_PROXY unless NODE_USE_ENV_PROXY is 1, so behind a proxy the
# validator's connectivity check reports offline. Set it for the Mintlify process alone: the runtime
# test replaces DNS and fetch in its own process and must not route through a proxy.
if [ -n "${HTTPS_PROXY:-${https_proxy:-}}" ]; then
  export NODE_USE_ENV_PROXY=1
fi
cd "$root/docs/public"
exec "$mint" "$@"
