#!/usr/bin/env bash
# build.sh HOST OUTPUT_DIR   Compiles the plugin with the compiler of the runtime's own JBR.
set -euo pipefail
host=${1:?USAGE: build.sh HOST OUTPUT_DIR} output=${2:?USAGE: build.sh HOST OUTPUT_DIR}
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
classes=$output/classes
rm -rf "$classes" "$output/plugins/shardlab"
mkdir -p "$classes" "$output/plugins/shardlab/lib"
classpath=$(printf '%s:' "$host"/lib/*.jar "$host"/plugins/java/lib/*.jar "$host"/plugins/java/lib/modules/*.jar)
"$host/jbr/bin/java" -m jdk.compiler/com.sun.tools.javac.Main -nowarn -proc:none -d "$classes" -cp "$classpath" \
  "$here"/plugin/src/shardlab/*.java
cp -r "$here/plugin/resources/." "$classes/"
python3 -I -c '
import pathlib, sys, zipfile
source = pathlib.Path(sys.argv[1])
with zipfile.ZipFile(sys.argv[2], "w", zipfile.ZIP_DEFLATED) as jar:
    for file in sorted(p for p in source.rglob("*") if p.is_file()):
        jar.write(file, file.relative_to(source).as_posix())
' "$classes" "$output/plugins/shardlab/lib/shardlab.jar"
