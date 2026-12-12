#!/bin/bash
set -euo pipefail
umask 077
version=${1:?}
[[ "$version" =~ ^0\.0\.[0-9]+$ ]]
where=$(cd "$(dirname "$0")" && pwd)/releases/$version
mkdir -p "$where"
tag=developer-v$version
if [[ ! -s "$where/metadata.json" ]]; then
  gh api "repos/amichne/kast/releases/tags/$tag" --jq '{tag_name,published_at,target_commitish,id,html_url,assets:[.assets[]|{name,id,digest,size,content_type}]}' >"$where/metadata.json"
fi
jq -e --arg tag "$tag" '.tag_name==$tag and (.assets | length > 4)' "$where/metadata.json"
for name in build-record.json acceptance-{linux-x86_64,macos-aarch64}.json qualification-{linux-x86_64,macos-aarch64}.json;do
  if [[ ! -s "$where/$name" ]]; then
    gh release download -R amichne/kast "$tag" -D "$where" -p "$name"
  fi
  jq -e . "$where/$name" >/dev/null
  hash=$(jq -er --arg n "$name" '.assets[]|select(.name==$n)|.digest|select(startswith("sha256:"))' "$where/metadata.json")
  printf '%s  %s\n' "${hash#sha256:}" "$where/$name" | sha256sum -c -
done
jq -r '[.tag_name,.target_commitish,.published_at]|@tsv' "$where/metadata.json"

