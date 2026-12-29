"""Build pinned, disposable Java source trees. Keep all compiler answers outside the agent's workspace."""

import argparse
import shutil
import subprocess
import tempfile
from dataclasses import dataclass
from pathlib import Path

import overload_oracle as oracle
from output_workspaces import REPOSITORY, git
from overload_migration import KEY, Batch, screen


@dataclass(frozen=True)
class Project:
    repository: str
    revision: str
    tree: str
    module: str
    dependencies: str


PROJECTS = {
    "gson": Project(
        "google/gson", "828a97be0f8d58108b140b77df8dc76b657f4a87",
        "6652646287cf7ae57a0b1167cc40ef46faf600e2", "gson",
        """    implementation("com.google.errorprone:error_prone_annotations:2.27.0")
    testImplementation("com.google.truth:truth:1.4.2")
    testImplementation("com.google.guava:guava-testlib:33.2.0-jre")
    testImplementation("junit:junit:4.13.2")""",
    ),
    "lang": Project(
        "apache/commons-lang", "5b59487808d0b86a94ad7a1ebd4c200e09b7be09",
        "00122fd8ecc0b6978ea7f6dd59033a6763e935d5", "",
        """    testImplementation("org.apache.commons:commons-text:1.13.1") { exclude(group = "org.apache.commons", module = "commons-lang3") }
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testImplementation("org.junit-pioneer:junit-pioneer:2.3.0")
    testImplementation("org.easymock:easymock:5.6.0")
    testImplementation("org.openjdk.jmh:jmh-core:1.37")
    testImplementation("org.ow2.asm:asm:9.8")
    testImplementation("com.google.code.findbugs:jsr305:3.0.2")""",
    ),
}

POET = Project("square/kotlinpoet", "cfacd265062785a143e8540eca275999ff78ad43",
               "53c7af6e11e02b133bcbfca03901ab7b69b514f5", "kotlinpoet", "")

HTTP4K = Project("http4k/http4k", "6d7181f6338246ac2c7b1bb9e935fda6f090033d",
                 "c2a97ffac1c224cab32dffe3899ee80d771cf8a1", "http4k-core", "")

CORE_BUILD = """plugins { kotlin("jvm") version "1.9.25" }
configurations.all { exclude(group = "org.http4k", module = "http4k-core") }
dependencies {
    implementation("javax.servlet:javax.servlet-api:4.0.1")
    implementation("jakarta.servlet:jakarta.servlet-api:6.0.0")
    implementation("dev.forkhandles:result4k:2.6.0.0")
    implementation("dev.forkhandles:values4k:2.6.0.0")
    for (module in listOf("client-apache", "testing-approval", "testing-hamkrest",
                          "format-jackson", "client-websocket", "server-apache")) {
        testImplementation("org.http4k:http4k-$module:5.6.0.0")
    }
    testImplementation("org.junit.jupiter:junit-jupiter-params:5.10.0")
    testImplementation("org.apache.httpcomponents:httpcore:4.4.16")
}
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    kotlinOptions.jvmTarget = "17"
    kotlinOptions.freeCompilerArgs += listOf("-Xjvm-default=all")
}
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
tasks.register("classPath") {
    dependsOn("jar")
    val jars = configurations["testCompileClasspath"]
    val compiler = configurations["kotlinCompilerClasspath"]
    val core = tasks.named<Jar>("jar").flatMap { it.archiveFile }
    doLast {
        file("build/test.cp").writeText(jars.asPath + File.pathSeparator + core.get().asFile.absolutePath)
        file("build/compiler.cp").writeText(compiler.asPath)
    }
}
"""


POET_BUILD = """plugins { kotlin("jvm") version "1.8.21" }
dependencies {
    implementation(kotlin("reflect"))
    testImplementation(kotlin("test-junit"))
    testImplementation("com.google.truth:truth:1.1.3")
    testImplementation("com.google.testing.compile:compile-testing:0.21.0")
    testImplementation("com.google.jimfs:jimfs:1.2")
    testImplementation("org.eclipse.jdt.core.compiler:ecj:4.6.1")
}
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    kotlinOptions.jvmTarget = "17"
    kotlinOptions.freeCompilerArgs += listOf("-Xjvm-default=all", "-opt-in=com.squareup.kotlinpoet.DelicateKotlinPoetApi")
}

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
"""


def project_for(batch: Batch) -> Project:
    return POET if batch.project == POET.module else PROJECTS[batch.project]


def clean(root: Path, tree: str) -> None:
    if (git(root, "rev-parse", "HEAD^{tree}").decode().strip() != tree
            or git(root, "status", "--porcelain", "--untracked-files=all")
            or git(root, "ls-files", "--others", "--", "src")):
        raise ValueError(f"Different sources or build in {root}")


def commit(root: Path, message: str) -> None:
    git(root, "init", "-q")
    git(root, "-c", "core.autocrlf=false", "add", "-f", ".")
    git(root, "-c", "user.name=Migration fixture", "-c", "user.email=fixture@invalid",
        "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-qm", message)


def copy_sources(root: Path, clone: Path, project: Project) -> None:
    revision = f"{project.revision}:{project.module}"
    folder = "kotlin" if project == HTTP4K else "java"
    languages = {POET: {".java", ".kt"}, HTTP4K: {".kt"}}.get(project, {".java"})
    for directory in (f"src/main/{folder}", f"src/test/{folder}"):
        tree = git(clone, "ls-tree", "-rz", revision, "--", directory)
        for entry in tree.decode().rstrip("\0").split("\0"):
            metadata, name = entry.split("\t", 1)
            path = Path(name)
            if path.suffix not in languages or path.name == "module-info.java":
                continue
            mode, _, blob = metadata.split()
            if not path.is_relative_to(directory) or ".." in path.parts or mode not in ("100644", "100755"):
                raise ValueError(f"Invalid source {path}")
            (root / path).parent.mkdir(parents=True, exist_ok=True)
            (root / path).write_bytes(git(clone, "cat-file", "blob", blob))
    if project.module == "gson":
        config = "com/google/gson/internal/GsonBuildConfig.java"
        template = git(clone, "show", f"{revision}/src/main/java-templates/{config}")
        (root / "src/main/java" / config).write_bytes(template.replace(b"${project.version}", b"2.11.0"))


def stage(root: Path, name: str, sources: Path | None) -> None:
    project = {**PROJECTS, POET.module: POET, "core": HTTP4K}[name]
    root.mkdir(parents=True)
    if sources is None:
        with tempfile.TemporaryDirectory(dir=root.parent) as tmp:
            git(Path(tmp), "init", "-q")
            git(Path(tmp), "fetch", "-q", "--no-tags", "--depth=1",
                f"https://github.com/{project.repository}.git", project.revision)
            copy_sources(root, Path(tmp), project)
    else:
        copy_sources(root, sources / Path(project.repository).name, project)
    shutil.copy(REPOSITORY / "gradlew", root)
    shutil.copytree(REPOSITORY / "gradle/wrapper", root / "gradle/wrapper")
    (root / ".gitignore").write_text("build/\n.gradle/\n.kotlin/\n")
    (root / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx2g -Dfile.encoding=UTF-8\norg.gradle.workers.max=2\n"
        "kotlin.compiler.execution.strategy=in-process\n"
    )
    (root / "settings.gradle.kts").write_text(
        f'rootProject.name = "{name}"\ndependencyResolutionManagement {{ repositories {{ mavenCentral() }} }}\n'
    )
    if project in (POET, HTTP4K):
        wrapper = root / "gradle/wrapper/gradle-wrapper.properties"
        lines = wrapper.read_text().splitlines()
        for i, line in enumerate(lines):
            if line.startswith("distributionUrl="):
                lines[i] = line[:line.rindex("/")+1] + "gradle-8.10.2-bin.zip"
            elif line.startswith("distributionSha256Sum="):
                lines[i] = "distributionSha256Sum=31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
        wrapper.write_text("\n".join(lines) + "\n")
        (root / "build.gradle.kts").write_text(POET_BUILD if project == POET else CORE_BUILD)
    else:
        (root / "build.gradle.kts").write_text(
            "plugins { java }\ndependencies {\n" + project.dependencies + "\n}\n"
            'tasks.register("classPath") {\n    val jars = configurations["testCompileClasspath"]\n'
            '    doLast { file("build/test.cp").writeText(jars.asPath) }\n}\n'
        )
    commit(root, f"{project.repository}@{project.revision}")
    clean(root, project.tree)


def qualify(root: Path, api: Path, name: str) -> tuple[Batch, ...]:
    clean(root, PROJECTS[name].tree)
    subprocess.run(["./gradlew", "--no-daemon", "testClasses", "classPath"], cwd=root, check=True)
    helper = Path(__file__).with_name("ApiBindings.java").resolve()
    output = subprocess.check_output(["java", "-Xmx2g", str(helper)], cwd=root, text=True)
    methods = oracle.read(output.splitlines())
    batches = oracle.select(name, methods)
    oracle.prepare_api(root, api, methods, batches)
    for batch in batches:
        if not oracle.compiles(api, batch, batch.edits):
            raise ValueError(f"Expected patch did not compile: {batch.name}")
    clean(root, PROJECTS[name].tree)
    return batches


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("--sources", type=Path, help="Local clones named gson and commons-lang")
    args = parser.parse_args()
    batches = []
    for name in PROJECTS:
        root = args.root.resolve() / "work" / name
        stage(root, name, args.sources)
        batches.extend(qualify(root, args.root.resolve() / "api" / name, name))
    output = args.root / "bindings.tsv"
    oracle.freeze(batches, output)
    if output.read_bytes() != KEY.read_bytes():
        raise ValueError("Compiler bindings differ from the frozen case file")
    print(f"{len(batches)} qualified. Source screen: {', '.join(screen(batches))}")


if __name__ == "__main__":
    main()
