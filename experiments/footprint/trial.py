"""Exercise Kast in a new, disposable home. Run only against trusted checkouts and Gradle cache inputs."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import tempfile
from pathlib import Path
from xml.etree import ElementTree

from evidence import idea_log
from meter import Meter, snapshot

ROOT = Path(__file__).resolve().parents[2]
PREPARE = ROOT / "config/prepared-checkout/prepared-checkout"
LEDGER = "ledger/src/main/kotlin/fixture/preparedcheckout/ledger/Ledger.kt"


def git(root, *args):
    return subprocess.check_output(
        [
            "git",
            "-c",
            "user.name=trial",
            "-c",
            "user.email=t@invalid",
            "-C",
            root,
            *args,
        ],
        text=True,
    ).strip()


def fixture(root, counter):
    subprocess.run([PREPARE, "materialize", root], check=True)
    (root / ".gitignore").write_text(".gradle/\n.kotlin/\nbuild/\n")
    settings = root / "settings.gradle.kts"
    settings.write_text(settings.read_text().split("\n\n", 1)[1])
    build = root / "build.gradle.kts"
    build.write_text(
        "\n".join(
            line.replace("2.4.10", "2.4.21")
            for line in build.read_text().splitlines()
            if "storage-download" not in line
        )
        + f'\nfile("{counter}").appendText("configured\\n")\n'
    )
    with (root / "ledger/build.gradle.kts").open("a") as file:
        file.write("""
dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.3")
}
tasks.test { useJUnitPlatform() }
""")
    tests = root / "ledger/src/test/kotlin"
    tests.mkdir(parents=True)
    (
        tests / "LedgerTest.kt"
    ).write_text("""import fixture.preparedcheckout.ledger.Ledger
import org.junit.jupiter.api.Test
class LedgerTest {
    @Test fun initialBalance() {
        check(Ledger().total() == 0L)
    }
}
""")
    git(root, "add", ".")
    git(root, "commit", "-qm", "Add offline build probe")


def size(path):
    return (
        int(subprocess.check_output(["du", "-s", "-B1", path]).split()[0])
        if path.exists()
        else 0
    )


def digest(content):
    return hashlib.sha256(content).hexdigest()


class Trial:
    def __init__(self, args):
        self.args = args
        if Path(f"/run/user/{os.getuid()}/systemd/private").exists():
            raise RuntimeError(
                "use a disposable container or VM without a user manager so the sampler owns the complete process tree"
            )
        base = args.directory.resolve()
        if any(
            c
            not in "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789/-_."
            for c in str(base)
        ):
            raise ValueError(
                "use a simple absolute directory name for the Gradle fixture"
            )
        base.mkdir(mode=0o700)
        self.meter = Meter(base / "data")
        self.home = base / "home"
        self.home.mkdir()
        self.store = self.home / ".local/share/kast-workspaces"
        self.root = base / "ledger"
        self.counter = base / "count"
        self.env = dict(
            os.environ,
            HOME=str(self.home),
            PATH=f"{self.home}/.local/bin:{ROOT}/agent-tools/skills/kast/scripts:{os.environ['PATH']}",
        )
        for key in list(self.env):
            if key.startswith(("GRADLE_", "KAST_", "XDG_")) or key in (
                "CODEX_HOME",
                "CLAUDE_CONFIG_DIR",
            ):
                del self.env[key]
        self.revision = git(ROOT, "rev-parse", "HEAD")
        if args.repository_impact and args.mode != "repository":
            raise ValueError("repository impact requires the full checkout")
        if args.project_setup and args.mode != "repository":
            raise ValueError("use a project setup only for the repository workload")
        if args.mode == "repository":
            git(
                ROOT,
                "clone",
                "--no-checkout",
                "--no-hardlinks",
                "--quiet",
                str(ROOT),
                str(self.root),
            )
            git(self.root, "checkout", "-q", "--detach", self.revision)
            if args.project_setup:
                # Keep the dependency setup in the disposable checkout, visible to the native input tracker.
                extra = self.root / "footprint.gradle"
                with extra.open("xb") as f:
                    f.write(args.project_setup.read_bytes())
                with (self.root / "build.gradle.kts").open("a") as build:
                    build.write('\napply(from = "footprint.gradle")\n')
                self.meter.record("project-script", sha256=digest(extra.read_bytes()))
                if args.repository_impact:
                    # Only the disposable clone. The subsequent diff must contain just the Kotlin body edit.
                    git(self.root, "add", "-f", "build.gradle.kts", "footprint.gradle")
                    git(self.root, "commit", "-qm", "Use the local platform classpath")
            self.meter.record(
                "repository",
                kotlin_files=len(git(self.root, "ls-files", "*.kt").splitlines()),
            )
        else:
            fixture(self.root, self.counter)

    def wait_for_import_idle(self):
        self.meter.idle([1, 2, 4] if self.args.import_minutes == 3 else [1, 2])

    def run(self, name, *cmd, cwd=None, env=None, alongside=None):
        return self.meter.run(name, cmd, cwd or self.root, env or self.env, alongside)

    def state_files(self, pattern):
        yield from self.store.glob("containers/*/state/" + pattern)
        yield from self.store.glob("containers/*/generations/*/state/" + pattern)

    def disk(self, name):
        local = self.home / ".local"
        shared = self.store / "shared"
        gradle = shared / "gradle"
        ancillary = {}
        for key, rel in (
            ("other_checkout", "other"),
            ("independent_checkout", "independent"),
            ("build_gradle", "developer-gradle"),
        ):
            directory = self.home.parent / rel
            if directory.exists():
                ancillary[key] = size(directory)
        self.meter.record(
            name,
            total=size(local),
            outside_local=sum(
                size(path)
                for path in self.home.iterdir()
                if path != local and not path.is_symlink()
            ),
            downloads=size(local / "share/.kast-downloads"),
            control=size(local / "bin") + size(local / "share/kast"),
            runtimes=size(self.store / "runtimes"),
            jdks=size(shared / "jdks"),
            gradle=size(gradle),
            wrapper=size(gradle / "wrapper"),
            modules=size(gradle / "caches/modules-2"),
            snapshot=size(gradle / "kast-read-only"),
            transforms=sum(size(p) for p in gradle.glob("caches/*/transforms")),
            seeds=size(shared / "seeds"),
            containers=size(self.store / "containers"),
            indexes=sum(size(p) for p in self.state_files("system/index")),
            projects=sum(size(p) for p in self.state_files("system/projects")),
            checkout=size(self.root),
            **ancillary,
        )

    def install(self):
        version = self.args.commit or self.revision
        if self.args.downloads:
            dest = self.home / ".local/share/.kast-downloads"
            dest.mkdir(parents=True, mode=0o700)
            for file in self.args.downloads.iterdir():
                if (
                    file.is_file()
                    and not file.is_symlink()
                    and not file.name.startswith(".")
                ):
                    shutil.copy2(file, dest)
            self.meter.record("download-cache", bytes=size(dest))
        receipt = self.run(
            "install", "bash", ROOT / "install.sh", "--commit", version, "--json"
        )
        product = json.loads(receipt.splitlines()[0])["product"]
        installed = self.run("installed-version", "kast", "--version").decode().strip()
        if product["sourceRevision"] != version or installed != product["version"]:
            raise ValueError("wrong source")
        self.meter.record(
            "source", revision=version, version=product["version"], runner=self.revision
        )
        self.disk("installed")
        shared = self.store / "shared"
        shared.mkdir(exist_ok=True)
        gradle = shared / "gradle"
        if self.args.mode not in ("external", "private"):
            self.prime(gradle)
        if self.args.gradle_init:
            if self.args.mode != "repository":
                raise ValueError("init script only applies to the full repository")
            shutil.copyfile(self.args.gradle_init, gradle / "init.gradle")
            self.meter.record(
                "init-script", sha256=digest(self.args.gradle_init.read_bytes())
            )
        self.disk("primed")

    def prime(self, gradle):
        gradle.mkdir()
        for name in ("wrapper", "caches"):
            shutil.copytree(self.args.gradle / name, gradle / name, symlinks=True)
        properties = self.args.gradle / "gradle.properties"
        if properties.exists():
            shutil.copy2(properties, gradle)
        if self.args.bundled_jdk and gradle == self.store / "shared/gradle":
            if properties.exists():
                (gradle / "gradle.properties").write_text(
                    "".join(
                        l
                        for l in properties.read_text().splitlines(keepends=True)
                        if not l.startswith("org.gradle.java.home=")
                    )
                )
            self.meter.record("default-jdk")

    def installed_runtime(self):
        receipt = json.loads(
            (self.home / ".local/share/kast/management.json").read_text()
        )["product"]
        directory = Path(receipt["runtimeRoot"])
        if (
            directory.parent != self.store / "runtimes"
            or directory.resolve() != directory
            or directory.name != receipt["runtimeArchiveSha256"]
        ):
            raise RuntimeError("unexpected runtime in the private installation")
        return directory

    def candidate(self):
        # Only in this trial's newly installed home. Rebuild the CDS archive using the installer training command.
        installation = self.home / ".local/share/kast/installation"
        catalog = json.loads((installation / "share/kast/frontend.json").read_text())[
            "control"
        ]
        changed = {}
        for module, prefix in (
            ("adapters/headless/launch", "headless-launch"),
            ("distribution/managed", "distribution-managed"),
        ):
            sources = [
                f
                for f in (ROOT / "kotlin" / module / "build/libs").glob(
                    f"{prefix}-*.jar"
                )
                if "test-fixtures" not in f.name
            ]
            if len(sources) > 1:
                sources = [
                    f
                    for f in sources
                    if f.stem.endswith("-g" + git(ROOT, "rev-parse", "--short", "HEAD"))
                ]
            if len(sources) != 1:
                raise RuntimeError(f"expected one freshly built {prefix} JAR")
            source = sources[0]
            (target,) = (installation / "lib").glob(f"{prefix}-*.jar")
            shutil.copyfile(source, target)
            changed[target] = digest(source.read_bytes())
            if digest(target.read_bytes()) != changed[target]:
                raise RuntimeError(prefix)
        runtime = self.installed_runtime()
        archive = installation / catalog["sharedArchive"]
        archive.unlink()
        cp = ":".join(str(installation / entry) for entry in catalog["classPath"])
        with tempfile.TemporaryDirectory() as empty:
            subprocess.run(
                [
                    runtime / catalog["javaHomes"]["linux-x86_64"] / "bin/java",
                    f"-XX:ArchiveClassesAtExit={archive}",
                    "-XX:TieredStopAtLevel=1",
                    "-cp",
                    cp,
                    catalog["mainClass"],
                    *catalog["archiveTraining"],
                ],
                env={"HOME": empty, "PATH": "/usr/bin:/bin", "LC_ALL": "C"},
                check=True,
            )
        archive.chmod(0o644)
        changed[archive] = digest(archive.read_bytes())
        manifest = installation / "installation.json"
        document = json.loads(manifest.read_text())
        for entry in document["payloadFiles"]:
            path = installation / entry["path"]
            if path in changed:
                entry["sha256"] = "sha256:" + changed[path]
        manifest.write_text(json.dumps(document, separators=(",", ":")))
        self.meter.record(
            "local-jars", hashes={p.name: value for p, value in changed.items()}
        )

    def overlay(self):
        if self.args.candidate:
            self.candidate()
        if self.args.host_classes:
            self.plugin_classes(
                "local-host",
                self.args.host_classes,
                ("HostNativeActivity*.class", "HostProgressRecord*.class"),
                "HostNativeActivity$Companion.class",
            )
        if self.args.idle_classes:
            self.plugin_classes(
                "local-idle",
                self.args.idle_classes,
                ("HostIdleShutdownMonitor*.class",),
                "HostIdleShutdownMonitor.class",
            )

    def plugin_classes(self, label, classes, patterns, required):
        path = (
            self.installed_runtime()
            / "components/plugins/kast-ide-hosted/lib/kast-ide-hosted.jar"
        )
        package = Path("io/github/amichne/kast/runtime/hosted/lifecycle")
        names = sorted(
            p.relative_to(classes)
            for pattern in patterns
            for p in (classes / package).glob(pattern)
        )
        if package / required not in names:
            raise ValueError("missing local Host classes")
        with tempfile.TemporaryDirectory() as tmp:
            jar = Path(tmp) / path.name
            shutil.copyfile(path, jar)
            subprocess.run(["jar", "uf", jar, *names], cwd=classes, check=True)
            path.chmod(0o600)
            shutil.copyfile(jar, path)
            path.chmod(0o444)
        self.meter.record(
            label,
            sha256=digest(path.read_bytes()),
            classes=len(names),
            class_digest=digest(b"".join((classes / n).read_bytes() for n in names)),
        )

    def vm_options(self):
        additions = []
        if self.args.compiler_native:
            if self.args.mode != "buildsrc":
                raise ValueError(
                    "compiler instrumentation requires the buildSrc workload"
                )
            props = self.store / "shared/gradle/gradle.properties"
            if props.exists() and any(
                line.lstrip().startswith(
                    ("org.gradle.jvmargs", "kotlin.daemon.jvmargs")
                )
                for line in props.read_text().splitlines()
            ):
                raise ValueError("start with the default JVM arguments")
            with props.open("a") as file:
                file.write(
                    "\norg.gradle.jvmargs=-XX:MaxMetaspaceSize=384m -XX:+HeapDumpOnOutOfMemoryError "
                    "-Xms256m -Xmx512m -XX:NativeMemoryTracking=summary\n"
                    "kotlin.daemon.jvmargs=-XX:NativeMemoryTracking=summary\n"
                )
            self.meter.record("compiler-native")
        if self.args.page_cache or self.args.page_size:
            if self.args.mode not in ("probe", "repository", "session"):
                raise ValueError(
                    "page cache diagnostics require a disposable test profile"
                )
            if self.args.page_cache:
                additions.append(
                    f"-Dfile-page-cache.cache-capacity-mb={self.args.page_cache}"
                )
            if self.args.page_size:
                additions.append(
                    f"-Didea.paged.storage.page.size={self.args.page_size}"
                )
            self.meter.record("experimental-pages", options=additions)
        if self.args.periodic_gc or self.args.free_ratios:
            if self.args.mode not in ("probe", "repository", "retention", "session"):
                raise ValueError("GC options are experimental diagnostic conditions")
            options = ["-XX:MinHeapFreeRatio=20", "-XX:MaxHeapFreeRatio=40"]
            if self.args.periodic_gc:
                options.append("-XX:G1PeriodicGCInterval=60000")
            additions.extend(options)
            self.meter.record(
                "periodic-gc" if self.args.periodic_gc else "free-ratios",
                options=options,
            )
        if self.args.mode in ("probe", "retention", "development", "repository"):
            additions.extend(
                [
                    "-XX:NativeMemoryTracking=summary",
                    f"-Xlog:gc*:file={self.meter.output}/gc-%p.log:uptime,tags",
                ]
            )
        if additions:
            (options,) = self.store.glob("runtimes/*/host/bin/idea64.vmoptions")
            options.chmod(0o600)
            with options.open("a") as file:
                file.write("\n" + "\n".join(additions) + "\n")
            options.chmod(0o444)

    def observe(self, name):
        logs = [idea_log(p) for p in self.state_files("log/idea.log")]
        progress = [
            json.loads(p.read_text()) for p in self.state_files("host-progress.json")
        ]
        self.meter.record(
            name,
            progress=[(p["phase"], p["index"]["type"]) for p in progress],
            configured=len(self.counter.read_text().splitlines())
            if self.counter.exists()
            else 0,
            imports=sum(
                log.count(
                    'kast_workspace_import {"stage":"IMPORT_CALLBACK","outcome":"SUCCEEDED"'
                )
                for log in logs
            ),
            current=sum(
                log.count("kast_managed_import_reuse outcome=CURRENT") for log in logs
            ),
            processes=snapshot()["processes"],
        )

    def log_sizes(self, minute):
        # Stat-only snapshots so that logging and progress publication during idle are observable.
        self.meter.record(
            "idle-logs",
            minute=minute,
            idea=sum(p.stat().st_size for p in self.state_files("log/idea*.log")),
            gradle_import=sum(
                p.stat().st_size for p in self.state_files("log/gradle-import.log")
            ),
            daemons=sum(
                p.stat().st_size
                for p in self.store.glob("shared/gradle/daemon/*/*.out.log")
            ),
            progress_mtime_ns=[
                p.stat().st_mtime_ns for p in self.state_files("host-progress.json")
            ],
        )

    def callers(self, name, cwd=None):
        doc = json.loads(
            self.run(
                name,
                PREPARE,
                "check",
                "--workspace",
                cwd or self.root,
                "--tree",
                "main",
                cwd=cwd,
            )
        )
        if doc["type"] != "MATCHED":
            raise ValueError(doc["type"])
        self.meter.record(
            "callers-result",
            command=name,
            cli_ms=doc["elapsedMs"],
            count=len(doc["observed"]),
        )

    def single_caller(self, name, target, filename, caller, module=None):
        output = self.run(
            name,
            "kast",
            "query",
            "--name",
            target,
            *(["--in", module] if module else []),
            "--relation",
            "callers",
            "--json",
        )
        doc = json.loads(output)
        body = doc.get("document", {})
        counts = body.get("original_evidence_summary", {})
        callers = [
            (c["source"]["file"], c["source"]["qualifiedIdentity"])
            for item in body.get("items", [])
            for c in item.get("connections", [])
        ]
        if (
            doc.get("type") != "complete"
            or body.get("status") != "complete"
            or counts.get("failure_count") != 0
            or counts.get("omission_count") != 0
            or len(callers) != 1
            or callers[0][0] != filename
            or callers[0][1] != caller
        ):
            raise ValueError(name, callers, counts)
        self.meter.record(name + "-match", target=target, callers=callers)

    def live_change(self):
        self.meter.idle([1, 2])
        self.edit()
        self.affected("edit")
        self.observe("source-only")
        self.revert()
        source = self.root / LEDGER
        original = source.read_text()
        for i in range(1, 4 if self.args.import_minutes == 3 else 3):
            if i == 3:
                self.meter.idle([4], label="post-change")
                self.observe("before-third")
            module = f"rates{i}"
            target = f"unitRate{i}"
            kotlin = self.root / module / "src/main/kotlin"
            kotlin.mkdir(parents=True)
            (kotlin / "Rate.kt").write_text(
                f"package fixture.rates\n\nfun {target}(amount: Long): Long = {i}L * amount\n"
            )
            (self.root / module / "build.gradle.kts").write_text(
                'plugins { kotlin("jvm") }\n'
            )
            with (self.root / "settings.gradle.kts").open("a") as file:
                file.write(f'include(":{module}")\n')
            with (self.root / "ledger/build.gradle.kts").open("a") as file:
                file.write(f'dependencies {{ implementation(project(":{module}")) }}\n')
            source.write_text(
                original.replace(
                    "balance += amount", f"balance += fixture.rates.{target}(amount)"
                )
            )
            self.run(f"resync-{i}", "kast", "workspace", "wait")
            self.single_caller(
                f"new-module-{i}",
                target,
                LEDGER,
                "fixture.preparedcheckout.ledger.Ledger.record",
                module,
            )
            self.diagnostics(f"validated-{i}")
            self.observe(f"live-import-{i}")
        self.run("shutdown", "kast", "stop")
        self.observe("stopped")

    def affected(self, name, reference=None, alongside=None):
        raw = self.run(
            name,
            "kast-recipe",
            "affected",
            "--base",
            "HEAD",
            "--json",
            alongside=alongside,
        )
        document = json.loads(raw)
        expected = [
            "callers/src/main/kotlin/fixture/preparedcheckout/callers/" + f + ".kt:5"
            for f in ("Kept", "Removed")
        ]
        if (
            document["complete"] is not True
            or document["incomplete"]
            or [
                (c["name"], c["production"], c["uses_in_diff"])
                for c in document["changed"]
            ]
            != [("record", expected, 1), ("bonus", [], 0)]
            or (reference is not None and raw != reference)
        ):
            raise ValueError(f"{name}: incorrect affected report")
        self.meter.record(name + "-report", sha256=digest(raw))
        return raw

    def retire_store(self, label):
        if any(p["role"] == "host" for p in snapshot()["processes"]):
            raise RuntimeError("live Host")
        for path in (self.store / "containers", self.store / "shared/seeds"):
            if path.exists():
                path.rename(self.home.parent / (label + "-" + path.name))

    def edit(self, factor=2):
        path = self.root / LEDGER
        source = git(self.root, "show", "HEAD:" + LEDGER)
        path.write_text(
            source.replace(
                "balance += amount", f"balance += {factor} * amount"
            ).replace(
                "    fun total()",
                "    fun bonus(): Long = record(1)\n\n    fun total()",
            )
            + "\n"
        )

    def revert(self):
        git(self.root, "restore", "--", LEDGER)

    def session(self):
        self.disk("indexed")
        for i in range(5):
            self.callers(f"warm-{i}")
        self.edit()
        report = self.affected("edit")
        self.observe("after-edit")
        self.revert()
        self.callers("reverted")
        archive = self.home.parent / "prepared.zip"
        result = json.loads(
            self.run(
                "export",
                "kast",
                "index",
                "export",
                "--include-project",
                "--output",
                archive,
                "--json",
            )
        )
        if result["manifest"]["project"]["root"] != str(self.root):
            raise ValueError("missing project")
        self.meter.record("archive", bytes=archive.stat().st_size)
        self.observe("exported")
        self.retire_store("producer")
        self.edit()
        fresh = self.affected("fresh", report)
        (self.meter.output / "reference.json").write_bytes(fresh)
        self.observe("reference")
        self.run("stop-reference", "kast", "stop")
        self.retire_store("reference")
        self.revert()
        self.run("import", "kast", "index", "import", "--input", archive, "--json")
        self.observe("imported")
        self.edit()
        self.affected("prepared", fresh)
        self.observe("after-restore")
        self.disk("restored-disk")
        self.diagnostics()
        self.run("stop-prepared", "kast", "stop")
        self.observe("after-stop")
        self.affected("restart", fresh)
        self.observe("after-restart")
        build = self.root / "build.gradle.kts"
        with build.open("a") as stream:
            stream.write('\nsubprojects { version = "1.1" }\n')
        self.run("stop-before-invalidation", "kast", "stop")
        self.run("invalidate", "kast", "workspace", "wait")
        self.observe("reimported")
        git(self.root, "add", "build.gradle.kts")
        git(self.root, "commit", "-qm", "Change project version")
        self.affected("after-invalidation", fresh)
        self.observe("verified")
        self.run("shutdown", "kast", "stop")
        self.observe("stopped")

    def diagnostics(self, name="diagnostics", invalid=False):
        output = self.run(
            name, "kast", "diagnostic", "check", "--path", LEDGER, "--json"
        )
        doc = json.loads(output)
        body = doc.get("document", {})
        items = body.get("diagnostics")
        coverage = body.get("coverage")
        if (
            doc["type"] != "complete"
            or body.get("status") != "complete"
            or not isinstance(items, list)
            or (
                coverage is not None
                and (
                    coverage.get("exhaustive") is not True
                    or coverage.get("filesAnalyzed") != 1
                )
            )
        ):
            raise ValueError(
                "incomplete diagnostics", doc["type"], body.keys(), coverage
            )
        errors = [item for item in items if item.get("severity", "").lower() == "error"]
        if bool(errors) != invalid or any(
            item["location"]["file"] != LEDGER for item in errors
        ):
            raise ValueError(
                "unexpected diagnostic errors", name, [e["code"] for e in errors]
            )
        self.meter.record(
            "diagnostic-result",
            command=name,
            outcome=doc["type"],
            sha256=digest(output),
            coverage=coverage,
            errors=[item["code"] for item in errors],
        )

    def build(self, name, paired=False):
        normal = self.home.parent / "developer-gradle"
        env = dict(self.env, GRADLE_USER_HOME=str(normal))
        command = ["./gradlew", "--offline", "clean", "test"]
        if paired:
            self.affected(name, self.reference, alongside=(command, env))
        else:
            self.run(name, *command, env=env)
        result = self.root / "ledger/build/test-results/test/TEST-LedgerTest.xml"
        suite = ElementTree.parse(result).getroot()
        if any(
            suite.get(key) != value
            for key, value in (
                ("tests", "1"),
                ("failures", "0"),
                ("errors", "0"),
                ("skipped", "0"),
            )
        ):
            raise ValueError("JUnit result")
        self.meter.record(
            name + "-disk",
            checkout=size(self.root),
            gradle=size(normal),
            junit={k: suite.get(k) for k in ("tests", "errors", "failures", "skipped")},
        )

    def baseline(self):
        self.meter.idle([0.25])
        self.prime(self.home.parent / "developer-gradle")
        self.build("build-alone")
        self.build("build-repeated")
        self.observe("without-kast")

    def development(self):
        from maps import details
        from navigation import verify
        from probe import memory

        self.disk("indexed")
        self.wait_for_import_idle()
        self.observe("idle-end")
        self.edit()
        self.reference = self.affected("edit")
        self.observe("source-only")
        if (
            self.args.candidate
            and len(list(self.store.glob("shared/gradle/daemon/*/daemon-*.out.log")))
            != 1
        ):
            raise ValueError("new daemon after edit")
        self.build("alongside", paired=True)
        self.observe("build-verified")
        self.revert()
        self.callers("reverted")
        for batch in range(5):
            for i in range(20):
                self.callers(f"query-{batch}-{i}")
            for i in range(5):
                self.edit(3 + batch * 5 + i)
                self.affected(f"edit-{batch}-{i}", self.reference)
            self.revert()
            self.callers(f"revert-{batch}")
            memory(self.meter, f"batch-{batch}")
        self.observe("sustained")
        self.meter.record(
            "maps",
            items=[
                details(p["pid"])
                for p in snapshot()["processes"]
                if p["role"] in ("host", "watcher", "coordinator")
            ],
        )
        self.disk("sustained-disk")
        verify(self, LEDGER, "original")
        archive = self.home.parent / "portable.zip"
        self.run(
            "portable-export", "kast", "index", "export", "--output", archive, "--json"
        )
        self.meter.record("portable-archive", bytes=archive.stat().st_size)
        self.run(
            "portable-import", "kast", "index", "import", "--input", archive, "--json"
        )
        self.callers("restart")
        verify(self, LEDGER, "portable")
        self.disk("one")
        self.observe("one-active")
        worktree = self.home.parent / "other"
        git(self.root, "worktree", "add", "--detach", worktree, "HEAD")
        self.callers("worktree", worktree)
        self.disk("two")
        self.observe("two-active")
        independent = self.home.parent / "independent"
        fixture(independent, self.counter)
        self.callers("independent", independent)
        self.disk("three")
        self.observe("three-active")
        self.meter.idle([self.args.import_minutes + 1], label="workspace-idle")
        self.observe("three-settled")
        for i in range(3):
            cmd = [PREPARE, "check", "--workspace", self.root, "--tree", "main"]
            self.run(f"concurrent-{i}", *cmd, alongside=(cmd, self.env))
        self.edit()
        self.affected("isolated", self.reference)
        self.callers("unchanged-tree", worktree)
        self.callers("unchanged-independent", independent)
        self.finish_build()

    def private(self):
        # The private home is not created until workspace preparation. Use a checked, local wrapper ZIP.
        (distribution,) = self.args.gradle.glob("wrapper/dists/*/*/gradle-*-bin.zip")
        wrapper = self.root / "gradle/wrapper/gradle-wrapper.properties"
        checksum = digest(distribution.read_bytes())
        if "distributionSha256Sum=" + checksum not in wrapper.read_text().splitlines():
            raise ValueError("local Gradle distribution does not match the wrapper")
        wrapper.write_text(
            "".join(
                "distributionUrl=" + distribution.resolve().as_uri() + "\n"
                if line.startswith("distributionUrl=")
                else line
                for line in wrapper.read_text().splitlines(keepends=True)
            )
        )
        props = self.args.gradle / "gradle.properties"
        if props.exists():
            # Only network and toolchain settings. No user credentials may enter a Git fixture.
            keys = {"org.gradle.java.home", "systemProp.javax.net.ssl.trustStore"} | {
                f"systemProp.{protocol}.proxy{field}"
                for protocol in ("http", "https")
                for field in ("Host", "Port")
            }
            (self.root / "gradle.properties").write_text(
                "".join(
                    line
                    for line in props.read_text().splitlines(keepends=True)
                    if line.partition("=")[0] in keys
                )
            )
        git(self.root, "add", ".")
        git(self.root, "commit", "-qm", "Use the verified local wrapper distribution")
        self.env["KAST_WORKSPACE_DEPENDENCY_SHARING"] = "PRIVATE"
        self.meter.record("private-home", wrapper_sha256=checksum)

    def build_logic(self):
        module = self.root / "buildSrc"
        kotlin = module / "src/main/kotlin"
        kotlin.mkdir(parents=True)
        (module / "build.gradle.kts").write_text(
            'plugins { kotlin("jvm") version "2.4.21" }\nrepositories { mavenCentral() }\n'
        )
        (kotlin / "LedgerConvention.kt").write_text(
            'object LedgerConvention { const val PROJECT_VERSION = "1.0" }\n'
        )
        with (self.root / "build.gradle.kts").open("a") as build:
            build.write("version = LedgerConvention.PROJECT_VERSION\n")
        git(self.root, "add", ".")
        git(
            self.root,
            "commit",
            "-qm",
            "Compile a Kotlin build convention during model import",
        )
        self.meter.record("build-logic")

    def compiler_lifetime(self):
        from probe import memory

        memory(self.meter, "pre")
        self.meter.idle([1, 2, 4])
        self.observe("idle-end")
        self.edit()
        self.affected("edit")
        self.observe("source-only")
        self.run("shutdown", "kast", "stop")
        self.observe("stopped")
        self.meter.idle([0.5], label="post-stop-idle")
        self.observe("settled")

    def external(self):
        (record,) = self.state_files("gradle-home.json")
        home = self.home.parent / "developer-gradle"
        if json.loads(record.read_text())["path"] != str(home):
            raise RuntimeError("external home not in use")
        self.meter.record("external-home")
        self.wait_for_import_idle()
        self.observe("idle-end")
        self.edit()
        self.reference = self.affected("edit")
        self.observe("source-only")
        self.build("alongside", paired=True)
        self.observe("build-verified")
        self.finish_build()

    def finish_build(self):
        self.run("shutdown", "kast", "stop", "--all")
        self.observe("stopped")
        self.build("build-after-stop", paired=False)
        self.observe("after-build")
        # Only the private benchmark build home created by baseline(), after all builds have exited.
        self.run(
            "end-build-trial",
            "./gradlew",
            "--stop",
            env=dict(
                self.env, GRADLE_USER_HOME=str(self.home.parent / "developer-gradle")
            ),
        )
        self.meter.idle([0.25], label="post-build-idle")
        self.observe("post-build")

    def repository(self):
        from maps import details
        from probe import collect, memory

        module = "kotlin/distribution/managed"
        (source,) = (self.root / module).rglob("SharedDependencyCache.kt")
        filename = source.relative_to(self.root).as_posix()
        original = source.read_text()
        symbol = "excludedModuleEntry"

        def query(name, target=symbol):
            self.single_caller(
                name,
                target,
                filename,
                "io.github.amichne.kast.distribution.managed.copyCacheEntry",
                module,
            )

        query("first")
        self.observe("ready")
        self.disk("indexed")
        self.wait_for_import_idle()
        memory(self.meter, "pre")
        self.meter.record(
            "maps",
            items=[
                details(p["pid"])
                for p in snapshot()["processes"]
                if p["role"] in ("host", "watcher", "coordinator")
            ],
        )
        for batch in range(5):
            for i in range(5):
                target = symbol + str(5 * batch + i)
                source.write_text(original.replace(symbol, target))
                query(f"rename-{batch}-{i}", target)
                query(f"warm-{batch}-{i}", target)
            memory(self.meter, f"batch-{batch}")
        source.write_text(original)
        query("revert")
        self.observe("sustained-large")
        reference = None
        if self.args.repository_impact:
            before = 'return name.endsWith(".lock") || name == "gc.properties"'
            after = 'return name == "gc.properties" || name.endsWith(".lock")'
            if original.count(before) != 1:
                raise ValueError("unexpected source version")
            source.write_text(original.replace(before, after))
            if git(self.root, "diff", "--name-only", "HEAD") != filename:
                raise ValueError("unexpected repository diff")
            reference = self.repository_report("large-edit", filename, symbol)
            (self.meter.output / "reference.json").write_bytes(reference)
            self.observe("after-large-edit")
        collect(self, "large-live")
        self.run("stop-repository", "kast", "stop")
        self.observe("released")
        query("reopen")
        if (
            reference is not None
            and self.repository_report("large-restart", filename, symbol) != reference
        ):
            raise ValueError("repository affected report changed after restart")
        self.observe("restored")
        self.run("shutdown", "kast", "stop")
        self.observe("stopped")

    def repository_report(self, stage, filename, symbol):
        raw = self.run(stage, "kast-recipe", "affected", "--base", "HEAD", "--json")
        document = json.loads(raw)
        (change,) = document["changed"]
        if (
            document["complete"] is not True
            or document["incomplete"]
            or change["complete"] is not True
            or change["name"] != symbol
            or change["file"] != filename
            or change["production"] != [filename + ":197"]
            or change["uses_in_diff"] != 0
            or change["tests"]
        ):
            raise ValueError(stage, "incorrect repository impact")
        self.meter.record(stage + "-report", sha256=digest(raw))
        return raw

    def upgrade(self):
        self.run("old-prepare", "kast", "workspace", "wait")
        self.callers("old-query")
        self.disk("old-disk")
        self.observe("old-ready")
        self.run("upgrade", "kast", "upgrade", "--commit", self.revision, "--json")
        version = self.run("version", "kast", "--version").decode().strip()
        receipt = json.loads(
            (self.home / ".local/share/kast/management.json").read_text()
        )["product"]
        if receipt["sourceRevision"] != self.revision or receipt["version"] != version:
            raise RuntimeError("upgrade version")
        self.meter.record("upgraded", version=version, revision=self.revision)
        # Both the original installation and the upgrade transaction use unmodified releases.
        # Apply the local changes only on the destination, before the next workspace request.
        self.overlay()
        self.disk("new-disk")
        self.callers("new-query")
        self.observe("new-ready")
        self.run("shutdown", "kast", "stop")
        self.disk("after-upgrade")

    def execute(self):
        self.meter.record("import-window", minutes=self.args.import_minutes)
        if self.args.trim_native and self.args.mode != "probe":
            raise ValueError("native trimming is a Linux probe only")
        if self.args.us_english:
            if self.args.mode != "external":
                raise ValueError(
                    "locale controls the developer and import JVM compatibility experiment"
                )
            self.env["LC_ALL"] = "en_US.UTF-8"
            self.meter.record("locale", value=self.env["LC_ALL"])
        if self.args.heap:
            self.env["KAST_HOST_MAX_HEAP_MIB"] = str(self.args.heap)
            self.meter.record("heap-limit", mib=self.args.heap)
        if self.args.mode == "private":
            self.private()
        if self.args.mode == "buildsrc":
            self.build_logic()
        if self.args.mode == "short":
            self.env["KAST_HOST_IDLE_SHUTDOWN"] = "5"
            self.meter.record("short-idle", minutes=5)
        if self.args.mode == "multiplatform":
            from multiplatform import prepare

            prepare(self, LEDGER, git)
        if self.args.mode in ("development", "external"):
            self.baseline()
            if self.args.mode == "external":
                self.env["GRADLE_USER_HOME"] = str(
                    self.home.parent / "developer-gradle"
                )
        if self.args.mode == "upgrade" and not self.args.commit:
            raise ValueError("upgrade needs --commit OLD_SHA")
        self.install()
        if self.args.mode == "upgrade":
            return self.upgrade()
        self.overlay()
        if self.args.mode == "image":
            self.prime(self.home.parent / "developer-gradle")
            self.meter.record("image", path=str(self.home.parent))
            return
        self.vm_options()
        ready = self.run("cold", "kast", "workspace", "wait")
        if json.loads(ready.splitlines()[-1])["preparation"]["type"] != "ready":
            raise RuntimeError("preparation incomplete")
        if self.args.mode == "repository":
            return self.repository()
        self.callers("first")
        self.observe("ready")
        if self.args.mode == "multiplatform":
            from multiplatform import exercise

            return exercise(self, LEDGER)
        if self.args.mode == "private":
            (record,) = self.state_files("gradle-home.json")
            expected = record.parent / "home/.gradle"
            if json.loads(record.read_text())["path"] != str(expected):
                raise RuntimeError("private home was not selected")
            self.meter.record("private-size", bytes=size(expected))
            self.wait_for_import_idle()
            self.edit()
            self.affected("edit")
            self.observe("source-only")
            self.run("shutdown", "kast", "stop")
            self.observe("stopped")
            return
        if self.args.mode == "buildsrc":
            return self.compiler_lifetime()
        if self.args.mode == "development":
            return self.development()
        if self.args.mode == "external":
            return self.external()
        if self.args.mode == "change":
            return self.live_change()
        if self.args.mode == "profile":
            from flight import profile

            return profile(self)
        if self.args.mode == "session":
            return self.session()
        if self.args.mode == "lifecycle":
            from probe import lifecycle

            return lifecycle(self)
        if self.args.mode in ("probe", "retention"):
            from probe import probe

            return probe(self)
        self.meter.idle(
            [1, 5, 6] if self.args.mode == "short" else [1, 5, 15, 30, 60],
            observe=self.log_sizes,
        )
        self.observe("after-idle")
        self.disk("indexed")
        self.callers("reopen")
        self.observe("restored")
        self.run("shutdown", "kast", "stop")
        self.observe("stopped")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--downloads", type=Path)
    parser.add_argument("--gradle", type=Path, required=True)
    parser.add_argument("--commit")
    parser.add_argument(
        "--mode",
        choices=(
            "idle",
            "short",
            "image",
            "probe",
            "profile",
            "change",
            "buildsrc",
            "private",
            "retention",
            "lifecycle",
            "session",
            "development",
            "external",
            "upgrade",
            "repository",
            "multiplatform",
        ),
        default="idle",
    )
    parser.add_argument("--host-classes", type=Path)
    parser.add_argument("--idle-classes", type=Path)
    setup = parser.add_mutually_exclusive_group()
    setup.add_argument("--gradle-init", type=Path)
    setup.add_argument("--project-setup", type=Path)
    parser.add_argument("--candidate", action="store_true")
    gc = parser.add_mutually_exclusive_group()
    gc.add_argument("--periodic-gc", action="store_true")
    gc.add_argument("--free-ratios", action="store_true")
    parser.add_argument("--trim-native", action="store_true")
    parser.add_argument("--compiler-native", action="store_true")
    parser.add_argument("--repository-impact", action="store_true")
    parser.add_argument("--bundled-jdk", action="store_true")
    parser.add_argument("--us-english", action="store_true")
    parser.add_argument("--import-minutes", type=int, choices=(1, 3), default=3)
    parser.add_argument("--heap", type=int, choices=[1024, 1536, 2048, 4096])
    parser.add_argument("--page-cache", type=int, choices=[120, 160, 256])
    parser.add_argument("--page-size", type=int, choices=[2, 4])
    Trial(parser.parse_args()).execute()


if __name__ == "__main__":
    main()
