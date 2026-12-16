"""Add a JVM and JS multiplatform library with a generated common source to the same ledger fixture."""

MODEL = "model/src/commonMain/kotlin/Rate.kt"


def materialize(root, ledger, git):
    with (root / "settings.gradle.kts").open("a") as settings:
        settings.write('include(":model")\n')
    build = root / "build.gradle.kts"
    build.write_text(
        build.read_text()
        .replace(
            " apply false }",
            ' apply false\n    kotlin("multiplatform") version "2.4.21" apply false }',
        )
        .replace('    apply(plugin = "org.jetbrains.kotlin.jvm")\n', "")
    )
    with (root / "ledger/build.gradle.kts").open("a") as file:
        file.write('dependencies { implementation(project(":model")) }\n')
    model = root / MODEL
    model.parent.mkdir(parents=True)
    model.write_text(
        "package fixture.rates\n\nfun ledgerRate(): Long = generatedRate()\n"
    )
    (root / "model/build.gradle.kts").write_text(r"""plugins { kotlin("multiplatform") }

val output = layout.buildDirectory.dir("generated/commonMain")
val generateRate = tasks.register("generateRate") {
    outputs.dir(output)
    doLast {
        val file = output.get().file("GeneratedRate.kt").asFile
        file.parentFile.mkdirs()
        file.writeText("package fixture.rates\n\nfun generatedRate(): Long = 0L\n")
    }
}
kotlin {
    jvm()
    js { nodejs() }
    sourceSets.commonMain { kotlin.srcDir(generateRate) }
}
""")
    source = root / ledger
    source.write_text(
        source.read_text().replace(
            "total(): Long = balance",
            "total(): Long = balance + fixture.rates.ledgerRate()",
        )
    )
    git(root, "add", ".")
    git(
        root,
        "commit",
        "-qm",
        "Exercise multiplatform dependencies and generated sources",
    )


def check(trial, name, ledger):
    trial.single_caller(
        f"{name}-ledgerRate",
        "ledgerRate",
        ledger,
        "fixture.preparedcheckout.ledger.Ledger.total",
    )
    trial.single_caller(
        f"{name}-generatedRate", "generatedRate", MODEL, "fixture.rates.ledgerRate"
    )


def prepare(trial, ledger, git):
    import os

    materialize(trial.root, ledger, git)
    home = trial.home.parent / "developer-gradle"
    trial.prime(home)
    trial.run(
        "generate-build",
        "./gradlew",
        "--no-daemon",
        "--max-workers=2",
        ":model:generateRate",
        ":ledger:test",
        ":callers:compileKotlin",
        env=dict(trial.env, GRADLE_USER_HOME=os.fspath(home)),
    )
    if not (trial.root / "model/build/generated/commonMain/GeneratedRate.kt").exists():
        raise RuntimeError("generator did not run")
    trial.observe("generated")


def exercise(trial, ledger):
    check(trial, "resolved", ledger)
    trial.edit()
    reference = trial.affected("edit")
    trial.diagnostics()
    path = trial.root / ledger
    source = path.read_text()
    path.write_text(
        source.replace("balance += 2 * amount", "balance += missingKastRate(amount)")
    )
    trial.diagnostics("invalid", invalid=True)
    path.write_text(source)
    trial.diagnostics("corrected")
    trial.run("stop-multiplatform", "kast", "stop")
    trial.affected("restart", reference)
    check(trial, "restored", ledger)
    trial.observe("after-restart")
    trial.run("shutdown", "kast", "stop")
    trial.observe("stopped")
