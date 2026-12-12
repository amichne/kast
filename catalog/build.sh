#!/usr/bin/env bash
set -euo pipefail
umask 077
study=$(dirname "$(realpath "$0")")
out=$study/$1
mkdir "$out"
refA=a6a2ba448214b47a595528e085245a231752fdae
refB=$(git rev-parse "${2:?candidate}^{commit}")
export CGO_ENABLED=0 GOOS=linux GOARCH=amd64 GOAMD64=v1 GOARM64=v8.0
export GOTOOLCHAIN=go1.27.5 GOFLAGS= GOEXPERIMENT= GOWORK=off GOENV=off
git diff --name-only "$refA" "$refB" -- control-go > "$out/changed"
diff -u <(printf '%s\n' control-go/internal/frontend/catalog.go control-go/internal/frontend/catalog_test.go) "$out/changed"
printf '%s\n' "$refA" "$refB" > "$out/commits"
sha256sum "$study"/{study_test.go,build.sh,plan.md} > "$out/harness.sha256"
order=(A B)
extra=()
if [[ ${3:-} == reverse ]]; then order=(B A);extra=(-a);fi
for arm in "${order[@]}";do
    ref=ref$arm
    dst=$out/$arm
    mkdir "$dst"
    git archive "${!ref}" control-go/ | tar xf - -C "$dst"
    cp "$study/study_test.go" "$dst/control-go/internal/frontend/"
    (
        cd "$dst/control-go"
        go version | tee "$dst/version"
        go env GOOS GOARCH GOMAXPROCS CGO_ENABLED GOFLAGS
        set -x
        go build "${extra[@]}" -trimpath -buildvcs=false '-ldflags=-s -w -buildid=' -o "$dst/kast" ./cmd/kast
        go test -trimpath -buildvcs=false -c -o "$dst/measure" ./internal/frontend
        set +x
        sha256sum "$dst/kast" "$dst/measure" > "$dst/hashes.sha256"
        go version -m "$dst/kast" > "$dst/build-info"
    )
done
