#!/usr/bin/env bash
# fixtures.sh OUTPUT_DIR   Makes the small JARs for the correctness cases.
#   producer/app.jar   x.Keep, x.Change { before() }, x.Gone
#   consumer/app.jar   the next version: x.Keep, x.Change { after() }, no x.Gone
#   */first.jar        y.Same, y.Twice { first() }
#   */second.jar       y.Same with the same bytes, y.Twice { second() }
set -euo pipefail
output=${1:?USAGE: fixtures.sh OUTPUT_DIR}
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
rm -rf "$output"
mkdir -p "$output/producer" "$output/consumer/deeper"
pack() { # JAR package, then one class body per argument, as Name=body
  local jar=$1 package=$2 work spec
  shift 2
  work=$(mktemp -d)
  mkdir -p "$work/src" "$work/out"
  for spec in "$@"; do
    printf 'package %s; public class %s { %s }\n' "$package" "${spec%%=*}" "${spec#*=}" > "$work/src/${spec%%=*}.java"
  done
  javac --release 17 -g:none -d "$work/out" "$work"/src/*.java
  jar --create --file "$jar" --date 2020-01-01T00:00:00Z -C "$work/out" .
  rm -rf "$work"
}
pack "$output/producer/app.jar" x 'Keep=public void keep() {}' 'Change=public void before() {}' 'Gone=public void gone() {}'
pack "$output/consumer/deeper/app.jar" x 'Keep=public void keep() {}' 'Change=public void after() {}'
pack "$output/producer/first.jar" y 'Same=public void same() {}' 'Twice=public void first() {}'
pack "$output/producer/second.jar" y 'Same=public void same() {}' 'Twice=public void second() {}'
cp "$output/producer/first.jar" "$output/producer/second.jar" "$output/consumer/deeper/"
