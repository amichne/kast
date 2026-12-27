package support.architecture

import java.nio.file.FileSystem
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.util.Random
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf
import org.junit.jupiter.api.io.TempDir

class AmbientJvmEffectsTest {
    @Test
    fun `kernel cannot select process time environment path syntax or random values`(@TempDir directory: Path) {
        val policy = assertInstanceOf<ArchitecturePolicyValidation.Valid>(KastArchitecturePolicy.validate()).architecture
        val type = AmbientReads::class.java
        val bytecode = directory.resolve("AmbientReads.class")
        type.getResourceAsStream("/" + type.name.replace('.', '/') + ".class").use { stream ->
            Files.copy(requireNotNull(stream), bytecode)
        }
        val scanned = assertInstanceOf<BytecodeScanOutcome.Scanned>(
            JvmEffectScanner.scan(policy.modules.getValue(ModuleId.KERNEL), listOf(bytecode)),
        )
        val rejection = assertInstanceOf<ArchitectureAdmission.Rejected>(
            ArchitectureAdmission.evaluate(
                policy,
                ObservedArchitecture(
                    policy.modules.values.filter { it.lifecycle == ModuleLifecycle.ACTIVE }.map { it.id }.toSet(),
                    emptySet(),
                    scanned.effects(),
                ),
            ),
        )
        val findings = rejection.violations.map { assertInstanceOf<ArchitectureViolation.ForbiddenEffectUse>(it).observation }
        assertTrue(findings.all { it.module == ModuleId.KERNEL && it.caller.owner.internalName == type.name.replace('.', '/') })
        val expected = mapOf(
            "monotonic" to "SYSTEM_CLOCK:java/lang/System.nanoTime",
            "wall" to "SYSTEM_CLOCK:java/lang/System.currentTimeMillis",
            "unbound" to "SYSTEM_CLOCK:java/time/Instant.now",
            "environment" to "PROCESS_ENVIRONMENT:java/lang/System.getenv",
            "property" to "PROCESS_ENVIRONMENT:java/lang/System.getProperty",
            "tick" to "SYSTEM_CLOCK:java/time/Clock.tickMillis",
            "provider" to "DEFAULT_FILESYSTEM:java/nio/file/FileSystems.getDefault",
            "factory" to "DEFAULT_FILESYSTEM:java/nio/file/Path.of",
            "oldFactory" to "DEFAULT_FILESYSTEM:java/nio/file/Paths.get",
            "identity" to "RANDOM_SOURCE:java/util/UUID.randomUUID",
            "fraction" to "RANDOM_SOURCE:java/lang/Math.random",
            "generator" to "RANDOM_SOURCE:java/util/Random.<init>",
            "secret" to "RANDOM_SOURCE:java/security/SecureRandom.<init>",
            "perThread" to "RANDOM_SOURCE:java/util/concurrent/ThreadLocalRandom.current",
            "number" to "RANDOM_SOURCE:kotlin/random/Random\$Default.nextInt",
            "choice" to "RANDOM_SOURCE:kotlin/random/Random.Default",
            "order" to "RANDOM_SOURCE:kotlin/collections/CollectionsKt.shuffled",
        )
        assertEquals(
            expected.entries.map { it.key to it.value }.toSet() +
                ("number" to "RANDOM_SOURCE:kotlin/random/Random.Default"),
            findings.map { entry ->
                entry.caller.name.value to "${entry.effect}:${entry.target.owner.internalName}.${entry.target.name.value}"
            }.toSet(),
        )
    }

    @Test
    fun `a role that holds decisions cannot read a file or the network`() {
        val caller = JvmMember.of("example/Owner", "decide", "()V")
        val outsideReads = mapOf(
            JvmMember.of("java/nio/file/Files", "readString", "(Ljava/nio/file/Path;)Ljava/lang/String;") to
                ForbiddenEffect.PHYSICAL_SOURCE_READ,
            JvmMember.of("java/nio/file/Files", "walk", "(Ljava/nio/file/Path;)Ljava/util/stream/Stream;") to
                ForbiddenEffect.REPOSITORY_TRAVERSAL,
            JvmMember.of("java/net/URL", "openStream", "()Ljava/io/InputStream;") to ForbiddenEffect.NETWORK_ACCESS,
        )
        for (role in listOf(ModuleRole.KERNEL, ModuleRole.CONTRACT, ModuleRole.SPI, ModuleRole.SERVICE)) {
            assertEquals(
                outsideReads.mapValues { setOf(it.value) },
                outsideReads.mapValues { EffectRules.classify(role, caller, it.key) },
                role.name,
            )
        }
        // An adapter makes these reads for the core.
        assertTrue(outsideReads.keys.all { EffectRules.classify(ModuleRole.CLI, caller, it).isEmpty() })
    }

    @Test
    fun `detached evidence and kernel cannot acquire ambient exceptions even for an exact match`() {
        val target = JvmMember.of("java/lang/System", "nanoTime", "()J")
        val caller = JvmMember.of("example/Owner", "begin", "()J")
        for (owner in listOf(ModuleId.KERNEL, ModuleId.EVIDENCE_READ)) {
            val observation = EffectObservation(owner, ForbiddenEffect.SYSTEM_CLOCK, caller, target, caller)
            val row = "${owner.projectPath}\tSYSTEM_CLOCK\texample/Owner\tbegin\tjava/lang/System\tnanoTime\t()J\t()J"
            val review = assertInstanceOf<ExistingAmbientEffects.Review.Rejected>(
                ExistingAmbientEffects.reconcile(listOf(ExistingAmbientEffects.header, row), setOf(observation)),
            )
            assertEquals(listOf("Ambient effects cannot be authorized for ${owner.projectPath}"), review.issues)
        }
    }

    @Test
    fun `one reviewed reference confers no authority on another member or effect`() {
        val target = JvmMember.of("java/lang/System", "nanoTime", "()J")
        val caller = JvmMember.of("example/Owner", "begin", "()J")
        val call = EffectObservation(ModuleId.CLI, ForbiddenEffect.SYSTEM_CLOCK, caller, target, caller)
        val other = JvmMember.of("example/Owner", "end", "()J")
        val neighbors = setOf(
            call.copy(caller = JvmMember.of("example/Owner", "begin", "(I)J")),
            call.copy(module = ModuleId.KERNEL),
            call.copy(caller = other, compiledCaller = other),
            call.copy(target = JvmMember.of("java/lang/System", "currentTimeMillis", "()J")),
            call.copy(effect = ForbiddenEffect.FILESYSTEM_WRITE),
        )
        val header = ExistingAmbientEffects.header
        val row = ":cli\tSYSTEM_CLOCK\texample/Owner\tbegin\tjava/lang/System\tnanoTime\t()J\t()J"
        val result = assertInstanceOf<ExistingAmbientEffects.Review.Accepted>(
            ExistingAmbientEffects.reconcile(listOf(header, row), neighbors + call),
        )
        assertEquals(neighbors, result.remaining)
        assertInstanceOf<ExistingAmbientEffects.Review.Rejected>(
            ExistingAmbientEffects.reconcile(listOf(header, row), neighbors),
        )
        assertInstanceOf<ExistingAmbientEffects.Review.Rejected>(
            ExistingAmbientEffects.reconcile(listOf(header, row, row), setOf(call)),
        )
        assertInstanceOf<ExistingAmbientEffects.Review.Rejected>(
            ExistingAmbientEffects.reconcile(listOf(header, row.replace("SYSTEM_CLOCK", "FILESYSTEM_WRITE")), neighbors),
        )
    }
}

private class AmbientReads {
    fun monotonic() = System.nanoTime()
    fun wall() = System.currentTimeMillis()
    fun unbound(): Instant = Instant.now()
    fun supplied(clock: Clock): Instant = Instant.now(clock)
    fun elapsed(started: Long, now: Long) = now - started
    fun environment(name: String): String? = System.getenv(name)
    fun property(name: String): String? = System.getProperty(name)
    fun tick(): Clock = Clock.tickMillis(java.time.ZoneOffset.UTC)
    fun provider(): FileSystem = FileSystems.getDefault()
    fun factory(path: String): Path = Path.of(path)
    fun oldFactory(path: String): Path = Paths.get(path)
    fun identity(): UUID = UUID.randomUUID()
    fun fraction(): Double = Math.random()
    fun generator() = Random()
    fun seeded(seed: Long) = Random(seed)
    fun secret() = SecureRandom()
    fun perThread(): ThreadLocalRandom = ThreadLocalRandom.current()
    fun number(): Int = kotlin.random.Random.nextInt()
    fun choice(values: List<Int>): Int = values.random()
    fun order(values: List<Int>): List<Int> = values.shuffled()
    fun suppliedOrder(values: List<Int>, random: kotlin.random.Random): List<Int> = values.shuffled(random)
    fun parsed(text: String): UUID = UUID.fromString(text)
    fun typed(path: Path): Path = path.normalize()
}
