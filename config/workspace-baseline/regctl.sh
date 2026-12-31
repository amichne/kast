# shellcheck shell=bash
# Set regctl to a registry client that is pinned by digest and signed in to the GitHub container registry.
tool=$(mktemp -d)
trap 'rm -rf -- "$tool"' EXIT
regctl=$tool/regctl
curl -fsSL --retry 3 https://github.com/regclient/regclient/releases/download/v0.12.1/regctl-linux-amd64 -o "$regctl"
echo "8dce4cda2c628b0eda89665f7dbaf7fbbeeef0a9cd4b248a31d310ecad447fe6  $regctl" | sha256sum -c - >&2
chmod 700 "$regctl"
export REGCTL_CONFIG=$tool/config.json
"$regctl" registry login ghcr.io --user "${GITHUB_ACTOR:?MISSING_ENV: GITHUB_ACTOR}" --pass-stdin \
  <<< "${GH_TOKEN:?MISSING_ENV: GH_TOKEN}" >&2
