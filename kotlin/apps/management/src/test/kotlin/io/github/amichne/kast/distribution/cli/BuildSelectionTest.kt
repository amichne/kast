package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BuildSelectionTest {
    @Test
    fun `complete record rejects missing unsupported duplicate and runtime mismatched targets`() {
        val record = productEntry().record
        val first = record.targets.first()
        for (targets in
            listOf(
                record.targets.take(1),
                listOf(first, first),
                listOf(first.copy(target = "linux-aarch64"), record.targets.last()),
                listOf(first.copy(runtime = first.runtime.copy(sha256 = "9".repeat(64))), record.targets.last()),
                listOf(first.copy(qualification = first.qualification.copy(kind = "SCRIPTED")), record.targets.last()),
                listOf(
                    first.copy(qualification = first.qualification.copy(outcome = "NOT_RUN")),
                    record.targets.last(),
                ),
            )) {
            assertFalse(validProductRecord(record.copy(targets = targets)))
        }
        assertTrue(validProductRecord(record))
    }
}

class LocalProductProvenanceTest {
    @Test
    fun `local producer wire shape decodes without CI identities`() {
        val record = productEntry().record
        val localWire =
            managementJson
                .encodeToString(record)
                .replace(
                    managementJson.encodeToString(record.producer),
                    managementJson.encodeToString(LocalProductProducer()),
                )
        val decoded = managementJson.decodeFromString<ProductBuildRecord>(localWire)
        assertEquals(localWire, managementJson.encodeToString(decoded))
    }

    @Test
    fun `provenance serialization preserves CI shape and requires the local discriminator`() {
        val published = productEntry().record
        val encoded = managementJson.parseToJsonElement(managementJson.encodeToString(published)).jsonObject
        val producer = encoded.getValue("producer").jsonObject
        assertEquals(setOf("runId", "runAttempt", "workflow"), producer.keys)
        assertEquals("123", producer.getValue("runId").toString())
        assertEquals("1", producer.getValue("runAttempt").toString())
        assertEquals(".github/workflows/ci.yml", producer.getValue("workflow").jsonPrimitive.content)
        val local = localProductRecord(published, "linux-x86_64")
        for (json in listOf(managementJson, Json { encodeDefaults = false })) {
            val actual = json.parseToJsonElement(json.encodeToString(local)).jsonObject
            val producers =
                listOf(
                    actual.getValue("producer"),
                    actual
                        .getValue("targets")
                        .jsonArray
                        .single()
                        .jsonObject
                        .getValue("qualification")
                        .jsonObject
                        .getValue("producer"),
                )
            for (value in producers) {
                assertEquals(setOf("kind"), value.jsonObject.keys)
                assertEquals("LOCAL", value.jsonObject.getValue("kind").jsonPrimitive.content)
            }
            assertEquals(local, json.decodeFromString<ProductBuildRecord>(json.encodeToString(local)))
        }
        for (invalid in
            listOf(
                managementJson.encodeToString(LocalProductProducer()).replace("LOCAL", "REMOTE"),
                managementJson
                    .encodeToString(published.producer)
                    .replace("workflow", "kind")
                    .replace(".github/workflows/ci.yml", "LOCAL"),
                managementJson.encodeToString(Unit),
                managementJson.encodeToString(emptyList<String>()),
                managementJson.encodeToString<String?>(null),
            )) {
            assertThrows(SerializationException::class.java) {
                val _ = managementJson.decodeFromString<ProductProvenance>(invalid)
            }
        }
    }

    @Test
    fun `installed local records reject wrong schemas targets identities and mixed provenance`() {
        val published = productEntry().record
        val local = localProductRecord(published, "linux-x86_64")
        val target = local.targets.single()
        assertTrue(validInstalledProductRecord(published))
        assertTrue(validInstalledProductRecord(local))
        assertTrue(validInstalledProductRecord(localProductRecord(published, "macos-aarch64")))
        for (invalid in
            listOf(
                local.copy(schemaVersion = 2),
                local.copy(schemaVersion = 3),
                local.copy(schemaVersion = 5),
                local.copy(producer = published.producer),
                local.copy(targets = listOf(target.copy(qualification = published.targets.first().qualification))),
                local.copy(targets = emptyList()),
                local.copy(targets = listOf(target, target)),
                local.copy(targets = listOf(target, localProductRecord(published, "macos-aarch64").targets.single())),
                local.copy(targets = listOf(target.copy(target = "linux-aarch64"))),
                local.copy(sourceRevision = "0".repeat(40)),
                local.copy(sourceTree = "not-a-tree"),
                local.copy(targets = listOf(target.copy(runtime = target.runtime.copy(sha256 = "invalid")))),
                published.copy(producer = LocalProductProducer()),
                published.copy(targets = listOf(target, published.targets.last())),
            )) {
            assertFalse(validInstalledProductRecord(invalid), invalid.toString())
            assertFalse(validProductRecord(invalid), invalid.toString())
        }
        val base = ProductAsset("kast-runtime-base-linux-x86_64-${"9".repeat(64)}.zip", "9".repeat(64), 42)
        val split =
            target.copy(
                runtimeBase = base,
                qualification =
                    target.qualification.copy(
                        composition =
                            NativeCompositionEvidence(
                                base.sha256,
                                "a".repeat(64),
                                "b".repeat(64),
                                target.runtime.sha256,
                            )
                    ),
            )
        assertTrue(validInstalledProductRecord(local.copy(targets = listOf(split))))
        assertFalse(validInstalledProductRecord(local.copy(targets = listOf(split.copy(runtimeBase = null)))))
        assertFalse(validInstalledProductRecord(local.copy(targets = listOf(target.copy(runtimeBase = base)))))
    }

    @Test
    fun `catalog never admits local provenance`() {
        val entry = productEntry()
        val local = localProductRecord(entry.record, "linux-x86_64")
        for (record in
            listOf(
                local,
                entry.record.copy(producer = LocalProductProducer()),
                entry.record.copy(targets = listOf(local.targets.single(), entry.record.targets.last())),
            )) {
            assertFalse(validProductRecord(record))
            val catalog = managementJson.encodeToString(ProductBuildCatalog(2, listOf(entry.copy(record = record))))
            assertEquals(
                SelectionAdmission.Rejected(BuildSelectionFailure.CATALOG_UNAVAILABLE),
                AdmittedBuildCatalog.decode(catalog),
            )
        }
    }

    @Test
    fun `installed local runtime requires a private pinned developer reference`(@TempDir temporary: Path) {
        val fixture = productFixture(temporary)
        val recordPath = fixture.installation.resolve("share/kast/build-record.json")
        val original = containerJson.decodeFromString<ProductBuildRecord>(Files.readString(recordPath))
        val local = localProductRecord(original, fixture.reference.target)
        Files.writeString(recordPath, containerJson.encodeToString(local))
        val reference =
            fixture.reference.copy(
                buildRecordSha256 = sha256(recordPath),
                policy = ProductSelectionPolicy.PinnedBuild,
            )
        writeProductReference(fixture.installation, reference)
        val admitted = InstalledProductRuntime.read(fixture.installation, fixture.runtime.manifest.platform)
        assertTrue(admitted is Refinement.Refined, admitted.toString())
        val runtime = (admitted as Refinement.Refined).value
        assertEquals(local, runtime.record)
        assertEquals(fixture.runtime.root, runtime.runtime.root)
        assertEquals(Refinement.Refined(Unit), runtime.admitCurrent())
        for (invalid in
            listOf(
                reference.copy(publicVersion = "1.2.3"),
                reference.copy(publicVersion = "1.2.3", releaseTag = "v1.2.3"),
                reference.copy(policy = ProductSelectionPolicy.TrackMain),
                reference.copy(policy = ProductSelectionPolicy.TrackStable),
                reference.copy(releaseTag = "developer-v0.0.124"),
            )) {
            writeProductReference(fixture.installation, invalid)
            assertEquals(
                Refinement.Rejected(ContainerFailure.INVALID_RECORD),
                InstalledProductRuntime.read(fixture.installation, fixture.runtime.manifest.platform),
                invalid.toString(),
            )
        }
    }

    @Test
    fun `installed product is local only when its owned record names a local producer`(@TempDir temporary: Path) {
        val fixture = productFixture(temporary)
        val root = fixture.installation.parent
        assertFalse(installedProductIsLocal(root))
        val recordPath = fixture.installation.resolve("share/kast/build-record.json")
        val original = containerJson.decodeFromString<ProductBuildRecord>(Files.readString(recordPath))
        Files.writeString(
            recordPath,
            containerJson.encodeToString(localProductRecord(original, fixture.reference.target)),
        )
        assertFalse(installedProductIsLocal(root))
        writeProductReference(
            fixture.installation,
            fixture.reference.copy(
                buildRecordSha256 = sha256(recordPath),
                policy = ProductSelectionPolicy.PinnedBuild,
            ),
        )
        assertTrue(installedProductIsLocal(root))
    }
}

class PublishedProductBuildSelectionTest {
    @Test
    fun `separated runtime records bind both target bases and native composition evidence`() {
        val entry = productEntry()
        val targets =
            entry.record.targets.map { target ->
                val digest = if (target.target == "linux-x86_64") "8".repeat(64) else "9".repeat(64)
                target.copy(
                    runtimeBase = ProductAsset("kast-runtime-base-${target.target}-$digest.zip", digest, 321),
                    qualification =
                        target.qualification.copy(
                            composition =
                                NativeCompositionEvidence(
                                    digest,
                                    "a".repeat(64),
                                    "b".repeat(64),
                                    target.runtime.sha256,
                                )
                        ),
                )
            }
        val mac = entry.record.copy(schemaVersion = 5, targets = listOf(targets.last()))
        assertTrue(validProductRecord(mac))
        assertFalse(validProductRecord(mac.copy(schemaVersion = 3)))
        assertFalse(validProductRecord(mac.copy(targets = listOf(targets.first()))))
        val record = entry.record.copy(schemaVersion = 3, targets = targets)
        assertTrue(validProductRecord(record))
        val catalog = managementJson.encodeToString(ProductBuildCatalog(2, listOf(entry.copy(record = record))))
        assertTrue(AdmittedBuildCatalog.decode(catalog) is SelectionAdmission.Admitted)
        assertFalse(validProductRecord(record.copy(schemaVersion = 2)))
        val first = targets.first()
        for (invalid in
            listOf(
                first.copy(runtimeBase = null),
                first.copy(qualification = first.qualification.copy(composition = null)),
                first.copy(runtimeBase = targets.last().runtimeBase),
                first.copy(
                    qualification =
                        first.qualification.copy(
                            composition =
                                NativeCompositionEvidence(
                                    "8".repeat(64),
                                    "a".repeat(64),
                                    "b".repeat(64),
                                    "c".repeat(64),
                                )
                        )
                ),
            )) assertFalse(validProductRecord(record.copy(targets = listOf(invalid, targets.last()))))
    }

    @Test
    fun `stable channel reads the latest release mapping and not the rate limited API`() {
        val mapping = managementJson.encodeToString(PublicReleaseMapping(1, "1.2.3", "9".repeat(64)))
        val reads = mutableListOf<String>()
        val stable = latestStable { url ->
            reads += url
            ReleaseDocumentRead.Read(mapping)
        }
        assertEquals("1.2.3", (stable as SelectionAdmission.Admitted).value.value)
        assertEquals(
            listOf("https://github.com/amichne/kast/releases/latest/download/release-mapping.json"),
            reads,
        )
        for (invalid in listOf("{", managementJson.encodeToString(PublicReleaseMapping(2, "1.2.3", "9".repeat(64))))) {
            assertEquals(
                SelectionAdmission.Rejected(BuildSelectionFailure.ARTIFACT_INVALID),
                latestStable { ReleaseDocumentRead.Read(invalid) },
            )
        }
    }

    @Test
    fun `catalog rejects an alias for another source revision`() {
        val entry = productEntry().copy(mainRevision = "c".repeat(40))
        val catalog = managementJson.encodeToString(ProductBuildCatalog(2, listOf(entry)))
        assertEquals(
            SelectionAdmission.Rejected(BuildSelectionFailure.CATALOG_UNAVAILABLE),
            AdmittedBuildCatalog.decode(catalog),
        )
    }
}

internal fun localProductRecord(record: ProductBuildRecord, platform: String): ProductBuildRecord {
    val target = record.targets.single { it.target == platform }
    return record.copy(
        schemaVersion = 4,
        producer = LocalProductProducer(),
        targets = listOf(target.copy(qualification = target.qualification.copy(producer = LocalProductProducer()))),
    )
}

internal fun productEntry(): ProductBuildEntry {
    val targets =
        listOf("linux-x86_64", "macos-aarch64").map { target ->
            ProductTarget(
                target,
                ProductInputs("1".repeat(64), "2".repeat(64), "3".repeat(64), "4".repeat(64)),
                ProductAsset("kast-composed-setup-v0.0.123-$target.tar.gz", "5".repeat(64), 17),
                ProductAsset("kast-runtime-v0.0.123-$target.zip", "6".repeat(64), 19),
                NativeQualification(
                    ProductAsset("qualification-$target.json", "7".repeat(64), 23),
                    ProductProducer(456, 2, ".github/workflows/composed-linux.yml"),
                    "5".repeat(64),
                    "6".repeat(64),
                    "8".repeat(64),
                    "NATIVE",
                    "COMPLETE",
                ),
            )
        }
    return ProductBuildEntry(
        "a".repeat(40),
        "developer-v0.0.123",
        ProductBuildRecord(
            2,
            "amichne/kast",
            "a".repeat(40),
            "b".repeat(40),
            "0.0.123",
            ProductProducer(123, 1, ".github/workflows/ci.yml"),
            targets,
        ),
        "c".repeat(64),
    )
}
