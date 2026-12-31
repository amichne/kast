# shellcheck shell=bash
# Set regctl to a registry client that is pinned by digest and signed in to the GitHub container registry.
tool=$(mktemp -d)
trap 'rm -rf -- "$tool"' EXIT
regctl=$tool/regctl
case $(uname -sm) in
  "Linux x86_64") build=linux-amd64 sum=8dce4cda2c628b0eda89665f7dbaf7fbbeeef0a9cd4b248a31d310ecad447fe6 ;;
  "Darwin arm64") build=darwin-arm64 sum=99c705ee27a8efedda3563252348c220562343c46d994505bf8b1a44018620f9 ;;
  *) echo "UNSUPPORTED_SYSTEM: $(uname -sm)" >&2; exit 2 ;;
esac
curl -fsSL --retry 3 "https://github.com/regclient/regclient/releases/download/v0.12.1/regctl-$build" -o "$regctl"
echo "$sum  $regctl" | shasum -a 256 -c - >&2
chmod 700 "$regctl"
export REGCTL_CONFIG=$tool/config.json
"$regctl" registry login ghcr.io --user "${GITHUB_ACTOR:?MISSING_ENV: GITHUB_ACTOR}" --pass-stdin \
  <<< "${GH_TOKEN:?MISSING_ENV: GH_TOKEN}" >&2
