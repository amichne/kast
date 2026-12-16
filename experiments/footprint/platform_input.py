"""Optional local classpath for the pinned benchmark when the IntelliJ Maven service is unavailable."""

import argparse
import hashlib
import json
import re
from pathlib import Path
from zipfile import ZipFile

BUILD = "263.8311.190"
SCRIPT = """SCOPE { project ->
    project.configurations.configureEach { config ->
        if (config.name.endsWith("IdeaDistribution")) {
            config.withDependencies { dependencies ->
                def idea = dependencies.findAll { it.group == "com.jetbrains.intellij.idea" && it.name == "ideaIC" && it.version == "VERSION" }
                if (!idea.isEmpty()) {
                    dependencies.removeAll(idea)
                    dependencies.add(project.dependencies.create(project.files("ARCHIVE")))
                }
            }
        }
    }
}
SCOPE { project ->
    project.configurations.configureEach { config ->
        config.withDependencies { dependencies ->
            def artifacts = dependencies.findAll { it.group == "com.jetbrains.intellij.platform" && it.version == "VERSION" && !it.name.startsWith("test-") }
            if (!artifacts.isEmpty()) {
                dependencies.removeAll(artifacts)
                dependencies.add(project.dependencies.create(project.fileTree("CLASSPATH").matching { include("**/*.jar") }))
            }
        }
    }
}
"""


def prepare(runtime, target):
    manifest = json.loads((runtime / "manifest.json").read_text())
    if manifest["platformBuild"] != BUILD or not re.fullmatch(
        r"/[A-Za-z0-9/_.-]+", str(target)
    ):
        raise ValueError(
            "use a simple absolute temporary directory and the matching installed runtime"
        )
    archive = target / "idea-libraries.zip"
    libraries = target / "lib"
    target.mkdir(mode=0o700)
    count = 0
    with ZipFile(archive, "x") as output:
        for entry in manifest["files"]:
            name = entry["path"]
            if not name.startswith(("host/lib/", "host/plugins/")) or not name.endswith(
                ".jar"
            ):
                continue
            path = runtime / name
            if entry["type"] != "FILE" or path.resolve() != path or ".." in path.parts:
                raise ValueError("unexpected platform library")
            content = path.read_bytes()
            if hashlib.sha256(content).hexdigest() != entry["sha256"]:
                raise ValueError(
                    "platform library does not match installation manifest"
                )
            relative = path.relative_to(runtime / "host")
            output.writestr(str(relative), content)
            if relative.parts[0] == "lib" and not relative.name.startswith(
                (
                    "intellij.libraries.kotlinx.serialization.",
                    "intellij.libraries.ktor.utils.jar",
                )
            ):
                dest = target / relative
                dest.parent.mkdir(parents=True, exist_ok=True)
                with dest.open("xb") as f:
                    f.write(content)
            count += 1
    if count != 582:
        raise ValueError("unexpected library count for the pinned Linux build")
    script = (
        SCRIPT.replace("VERSION", BUILD)
        .replace("ARCHIVE", str(archive))
        .replace("CLASSPATH", str(libraries))
    )
    (target / "idea.init.gradle").write_text(script.replace("SCOPE", "beforeProject"))
    (target / "idea.project.gradle").write_text(script.replace("SCOPE", "allprojects"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("runtime", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    prepare(args.runtime.resolve(), args.output.resolve())
