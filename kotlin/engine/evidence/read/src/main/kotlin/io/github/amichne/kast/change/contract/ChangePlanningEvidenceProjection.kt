package io.github.amichne.kast.change.contract

import io.github.amichne.kast.evidence.read.CanonicalMaterial
import io.github.amichne.kast.evidence.read.EvidenceCodec
import io.github.amichne.kast.evidence.read.NormalizedReadRoot
import io.github.amichne.kast.workspace.contract.SemanticReadRevisionKey
import kotlinx.serialization.Serializable

/** The durable plan contains whole page projections. Their order and UTF-16 framing are part of the plan identity. */
@Serializable
@JvmInline
value class ChangePlanningEvidenceProjection private constructor(private val encoded: String) :
    Comparable<ChangePlanningEvidenceProjection> {
    val material: CanonicalMaterial
        get() = CanonicalMaterial.written(encoded)

    fun isBlank(): Boolean = encoded.isBlank()

    override fun compareTo(other: ChangePlanningEvidenceProjection): Int = encoded.compareTo(other.encoded).compareTo(0)

    override fun toString(): String = "ChangePlanningEvidenceProjection"

    companion object {
        @EvidenceCodec
        fun <Row> page(
            header: String,
            rows: Iterable<Row>,
            project: (Row) -> CanonicalMaterial,
        ): ChangePlanningEvidenceProjection {
            val page = CanonicalMaterial.build {
                append(header)
                for (row in rows) utf16Field(project(row))
            }
            return ChangePlanningEvidenceProjection(page.text())
        }

        @EvidenceCodec
        fun diagnostics(
            root: NormalizedReadRoot,
            revision: SemanticReadRevisionKey,
            filesAndFacts: String,
        ): ChangePlanningEvidenceProjection {
            val page = CanonicalMaterial.build {
                utf16Field(root.spelling)
                utf16Field(revision)
                append(filesAndFacts)
            }
            return ChangePlanningEvidenceProjection(page.text())
        }
    }
}
