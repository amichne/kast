package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.kernel.Refinement
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WorkspaceConfigCommandTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `inspection distinguishes recorded sharing from the creation default without a Host`() {
        val case = RecordedWorkspace(temporary)
        val before = Files.readString(case.generated)
        val key = "KAST_WORKSPACE_DEPENDENCY_SHARING"
        val omitted = case.config("explain", key)
        val setting = omitted.getValue("settings").jsonArray.single().jsonObject
        assertEquals("SHARED", setting.getValue("value").jsonPrimitive.content)
        assertEquals("DEFAULT", setting.getValue("source").jsonPrimitive.content)
        val reuse = omitted.getValue("workspaceAccess").jsonObject
        assertEquals("REUSE_RECORDED", reuse.getValue("type").jsonPrimitive.content)
        assertEquals("PRIVATE", reuse.getValue("policy").jsonPrimitive.content)
        val access = case.config("set", key, "SHARED").getValue("workspaceAccess").jsonObject
        assertEquals("CONFIGURATION_CONFLICT", access.getValue("type").jsonPrimitive.content)
        val conflict = access.getValue("conflict").jsonObject
        assertEquals("DEPENDENCY_SHARING", conflict.getValue("type").jsonPrimitive.content)
        assertEquals("PRIVATE", conflict.getValue("recorded").jsonPrimitive.content)
        val restored = case.config("unset", key).getValue("workspaceAccess").jsonObject
        assertEquals(reuse, restored)
        assertEquals(before, Files.readString(case.generated))
    }

    @Test
    fun `inspection names a saved Gradle home that differs from the recorded one`() {
        val case = RecordedWorkspace(temporary)
        val key = "GRADLE_USER_HOME"
        val other = temporary.toRealPath()
        val overlay = Path.of(case.config("show").getValue("workspaceFile").jsonPrimitive.content)
        Files.createDirectories(overlay.parent)
        Files.writeString(overlay, "$key=$other\n")

        val explained = case.config("explain", key)
        val explanation = explained.getValue("explanation").jsonObject
        assertEquals("NEXT_WORKSPACE_CREATION", explanation.getValue("applicationBoundary").jsonPrimitive.content)
        assertTrue("kast stop" !in explanation.getValue("apply").jsonPrimitive.content)
        val access = explained.getValue("workspaceAccess").jsonObject
        assertEquals("CONFIGURATION_CONFLICT", access.getValue("type").jsonPrimitive.content)
        assertEquals(
            mapOf(
                "type" to "GRADLE_HOME",
                "recorded" to case.gradleHome.toString(),
                "requested" to other.toString(),
                "source" to "SAVED_WORKSPACE",
                "location" to overlay.toString(),
                "workspace" to case.workspace.toString(),
                "key" to key,
            ),
            access.getValue("conflict").jsonObject.mapValues { it.value.jsonPrimitive.content },
        )
    }

    @Test
    fun `config show omits a default read limit, and explain still reads it`() {
        val (workspace, overlay) = installedWorkspace("project")
        fun config(vararg command: String): JsonObject {
            val arguments = listOf("config", *command, "--workspace", workspace.toString(), "--json")
            val (code, output) = managementChild(temporary, arguments)
            assertEquals(0, code, output)
            return Json.parseToJsonElement(output).jsonObject
        }
        fun JsonObject.keys() =
            getValue("settings").jsonArray.map { it.jsonObject.getValue("key").jsonPrimitive.content }
        val tuned = "KAST_READ_SEMANTIC_WORK"

        val defaults = config("show").keys()
        assertTrue(defaults.none { it.startsWith("KAST_READ_") }, defaults.toString())
        assertTrue("KAST_WORKSPACE_DEPENDENCY_SHARING" in defaults, defaults.toString())
        assertEquals(listOf(tuned), config("explain", tuned).keys())

        // The installation scope owns read limits, so the workspace file cannot set one.
        val installationFile = overlay.parent.parent.parent.resolve("environment")
        Files.createDirectories(installationFile.parent)
        Files.writeString(installationFile, "$tuned=2000000\n")
        assertEquals(listOf(tuned), config("show").keys().filter { it.startsWith("KAST_READ_") })
    }

    @Test
    fun `workspace config reports its source and edits only the workspace overlay`() {
        val home = temporary.toRealPath()
        val installation = Files.createDirectories(home.resolve(".local/share/kast/installation"))
        Files.writeString(
            installation.resolve("installation.json"),
            managementJson.encodeToString(installationManifestFixture(installation.toString(), emptyList())),
        )
        val workspace = Files.createDirectory(home.resolve("project"))
        Files.writeString(workspace.resolve("settings.gradle.kts"), "")
        val id = MessageDigest.getInstance("SHA-256").digest(workspace.toString().toByteArray()).toHexString()
        val overlay = installation.resolve("config/workspaces/$id/environment")
        val args = listOf("--workspace", workspace.toString(), "--json")
        val key = "KAST_WORKSPACE_DEPENDENCY_SHARING"
        fun inspect(command: List<String>, source: String, value: String) {
            val (code, output) = managementChild(temporary, listOf("config") + command + args)
            assertEquals(0, code, output)
            val result = Json.parseToJsonElement(output).jsonObject
            assertEquals(overlay.toString(), result.getValue("workspaceFile").jsonPrimitive.content)
            val setting =
                result
                    .getValue("settings")
                    .jsonArray
                    .single { it.jsonObject["key"]?.jsonPrimitive?.content == key }
                    .jsonObject
            assertEquals(source, setting.getValue("source").jsonPrimitive.content)
            assertEquals(value, setting.getValue("value").jsonPrimitive.content)
        }
        inspect(listOf("show"), "DEFAULT", "SHARED")
        assertTrue(Files.notExists(overlay.parent))
        Files.createDirectories(overlay.parent)
        val other = "# keep this comment\nKAST_HOST_MAX_HEAP_MIB=2048\n"
        Files.writeString(overlay, other)
        inspect(listOf("set", key, "SHARED"), "SAVED_WORKSPACE", "SHARED")
        assertEquals(other + "$key=SHARED\n", Files.readString(overlay))
        inspect(listOf("explain", key), "SAVED_WORKSPACE", "SHARED")
        assertTrue(managementChild(temporary, listOf("config", "set", key, "typo") + args).first != 0)
        assertEquals(other + "$key=SHARED\n", Files.readString(overlay))
        inspect(listOf("unset", key), "DEFAULT", "SHARED")
        assertEquals(other, Files.readString(overlay))
        val installationFile = Files.writeString(installation.resolve("config/environment"), "$key=SHARED\n")
        inspect(listOf("set", key, "PRIVATE"), "SAVED_WORKSPACE", "PRIVATE")
        for (name in listOf("management.lock", "activation.lock")) {
            val lock = installation.parent.resolve(name)
            FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    val (code, output) = managementChild(temporary, listOf("config", "unset", key) + args)
                    assertTrue(code != 0, "$name did not exclude a workspace edit: $output")
                }
            }
        }
        inspect(listOf("explain", key), "SAVED_WORKSPACE", "PRIVATE")
        inspect(listOf("unset", key), "SAVED_INSTALLATION", "SHARED")
        assertEquals("$key=SHARED\n", Files.readString(installationFile))
        Files.delete(overlay)
        val generated = Files.writeString(home.resolve("generated-environment"), "keep")
        Files.createSymbolicLink(overlay, generated)
        assertTrue(managementChild(temporary, listOf("config", "set", key, "SHARED") + args).first != 0)
        assertEquals("keep", Files.readString(generated))
    }

    @Test
    fun `the Host heap is edited in place, admitted by its owner, and explains how to apply it`() {
        val (workspace, overlay) = installedWorkspace("my project")
        val args = listOf("--workspace", workspace.toString(), "--json")
        val heap = "KAST_HOST_MAX_HEAP_MIB"
        fun config(vararg command: String) =
            managementChild(temporary, listOf("config", *command) + args).let { (code, output) ->
                assertEquals(0, code, output)
                Json.parseToJsonElement(output).jsonObject
            }
        val unset = config("explain", heap).getValue("explanation").jsonObject
        assertEquals("null", unset.getValue("effective").toString())
        assertEquals("1024", unset.getValue("admittedRange").jsonObject.getValue("minimum").jsonPrimitive.content)
        assertEquals("NEXT_WORKER_LAUNCH", unset.getValue("applicationBoundary").jsonPrimitive.content)
        val quoted = "'$workspace'"
        assertEquals(
            "kast config set $heap <value> --workspace $quoted",
            unset.getValue("edit").jsonObject.getValue("set").jsonPrimitive.content,
        )
        assertTrue(unset.getValue("apply").jsonPrimitive.content.contains("kast stop --workspace $quoted"))

        Files.createDirectories(overlay.parent)
        Files.writeString(overlay, "# keep\n$heap=2048\nKAST_HOST_IDLE_SHUTDOWN=30\n")
        val raised = config("set", heap, "4096").getValue("explanation").jsonObject.getValue("effective").jsonObject
        assertEquals("4096", raised.getValue("value").jsonPrimitive.content)
        assertEquals("SAVED_WORKSPACE", raised.getValue("source").jsonPrimitive.content)
        assertEquals("# keep\n$heap=4096\nKAST_HOST_IDLE_SHUTDOWN=30\n", Files.readString(overlay))

        for (rejected in listOf("512", "40000", "4g", "")) {
            val (code, output) = managementChild(temporary, listOf("config", "set", heap, rejected) + args)
            assertTrue(code != 0, "$rejected was admitted: $output")
        }
        assertEquals("# keep\n$heap=4096\nKAST_HOST_IDLE_SHUTDOWN=30\n", Files.readString(overlay))

        val _ = config("unset", heap)
        assertEquals("# keep\nKAST_HOST_IDLE_SHUTDOWN=30\n", Files.readString(overlay))
        val (code, output) = managementChild(temporary, listOf("config", "set", "KAST_GRADLE_JAVA_HOME", "/jdk") + args)
        assertTrue(code != 0, output)
        assertEquals("# keep\nKAST_HOST_IDLE_SHUTDOWN=30\n", Files.readString(overlay))
    }

    @Test
    fun `each editable setting saves only the value its owner admits, in the owner's form`() {
        fun saved(setting: EditableWorkspaceSetting, raw: String) =
            when (val admitted = setting.admit(raw)) {
                is Refinement.Refined -> admitted.value.line
                is Refinement.Rejected -> admitted.failure.name
            }
        assertEquals("KAST_HOST_MAX_HEAP_MIB=8192", saved(EditableWorkspaceSetting.HOST_MAX_HEAP_MIB, "8192"))
        assertEquals("VALUE_REJECTED", saved(EditableWorkspaceSetting.HOST_MAX_HEAP_MIB, "1023"))
        assertEquals("VALUE_REJECTED", saved(EditableWorkspaceSetting.HOST_MAX_HEAP_MIB, "8g"))
        assertEquals("KAST_HOST_IDLE_SHUTDOWN=off", saved(EditableWorkspaceSetting.HOST_IDLE_SHUTDOWN, "off"))
        assertEquals("KAST_HOST_IDLE_SHUTDOWN=30", saved(EditableWorkspaceSetting.HOST_IDLE_SHUTDOWN, "30"))
        assertEquals("VALUE_REJECTED", saved(EditableWorkspaceSetting.HOST_IDLE_SHUTDOWN, "4"))
        assertEquals(
            "KAST_WORKSPACE_DEPENDENCY_SHARING=PRIVATE",
            saved(EditableWorkspaceSetting.WORKSPACE_DEPENDENCY_SHARING, "PRIVATE"),
        )
        assertEquals("VALUE_REJECTED", saved(EditableWorkspaceSetting.WORKSPACE_DEPENDENCY_SHARING, "private-ish"))
    }

    @Test
    fun `a baseline setting is not saved, and each refusal names the policy file`() {
        val (workspace, overlay) = installedWorkspace("project")
        fun refused(vararg command: String) {
            val (code, output) =
                managementChild(temporary, listOf("config", *command, "--workspace", workspace.toString()))
            assertTrue(code != 0 && "kast-baseline.json" in output, "$code: $output")
        }
        refused("set", "KAST_BASELINE", "ghcr.io/example/baseline:main")
        refused("explain", "KAST_BASELINE_TOKEN")
        Files.createDirectories(overlay.parent)
        Files.writeString(overlay, "KAST_BASELINE_MODE=required\n")
        refused("show")
    }

    @Test
    fun `a setting the command cannot edit names where it can be set`() {
        val (workspace, _) = installedWorkspace("project")
        val (code, output) =
            managementChild(
                temporary,
                listOf("config", "explain", "KAST_GRADLE_JAVA_HOME", "--workspace", workspace.toString(), "--json"),
            )
        assertEquals(0, code, output)
        val explanation = Json.parseToJsonElement(output).jsonObject.getValue("explanation").jsonObject
        assertEquals("null", explanation.getValue("edit").toString())
        assertTrue(explanation.getValue("sources").jsonArray.any { it.jsonPrimitive.content == "SAVED_WORKSPACE" })
    }

    private fun installedWorkspace(name: String): Pair<Path, Path> {
        val home = temporary.toRealPath()
        val installation = Files.createDirectories(home.resolve(".local/share/kast/installation"))
        Files.writeString(
            installation.resolve("installation.json"),
            managementJson.encodeToString(installationManifestFixture(installation.toString(), emptyList())),
        )
        val workspace = Files.createDirectory(home.resolve(name))
        Files.writeString(workspace.resolve("settings.gradle.kts"), "")
        val id = MessageDigest.getInstance("SHA-256").digest(workspace.toString().toByteArray()).toHexString()
        return workspace to installation.resolve("config/workspaces/$id/environment")
    }
}

/** Runs the management entry as a real child with only HOME set, and returns its status and standard output. */
/** One workspace that an installed product created with private dependencies. No Host runs for it. */
private class RecordedWorkspace(private val temporary: Path) {
    val workspace: Path
    val generated: Path
    val gradleHome: Path

    init {
        val home = temporary.toRealPath()
        val share = Files.createDirectories(home.resolve(".local/share"))
        val product = productFixture(share)
        workspace = Files.createDirectory(home.resolve("project"))
        Files.writeString(workspace.resolve("settings.gradle.kts"), "")
        val store = (containerStore(share.resolve("kast-workspaces")) as Refinement.Refined).value
        val creation =
            store.admitCreation(
                ContainerCommand.Create(null, null, null, false),
                workspace,
                WorkspaceDependencySharing.PRIVATE,
            )
        val recorded = store.create((creation as Refinement.Refined).value, product.runtime) as Refinement.Refined
        generated = recorded.value.configuration
        gradleHome = recorded.value.gradleHome
    }

    fun config(vararg command: String): JsonObject {
        val arguments = listOf("config", *command, "--workspace", workspace.toString(), "--json")
        val (code, output) = managementChild(temporary, arguments)
        assertEquals(0, code, output)
        return Json.parseToJsonElement(output).jsonObject
    }
}

private fun managementChild(temporary: Path, args: List<String>): Pair<Int, String> {
    val stdout = Files.createTempFile(temporary, "stdout", ".txt")
    val stderr = Files.createTempFile(temporary, "stderr", ".txt")
    val process =
        ProcessBuilder(
                listOf(
                    Path.of(System.getProperty("java.home"), "bin/java").toString(),
                    "-cp",
                    System.getProperty("java.class.path"),
                    "io.github.amichne.kast.distribution.cli.KastManagementMainKt",
                ) + args
            )
            .directory(temporary.toFile())
            .redirectOutput(stdout.toFile())
            .redirectError(stderr.toFile())
            .apply {
                environment().clear()
                environment()["HOME"] = temporary.toString()
            }
            .start()
    try {
        assertTrue(process.waitFor(20, TimeUnit.SECONDS), Files.readString(stderr))
        val status = process.exitValue()
        return status to Files.readString(if (status == 0) stdout else stderr)
    } finally {
        if (process.isAlive) process.destroyForcibly().waitFor()
    }
}
