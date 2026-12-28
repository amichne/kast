@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.evidence.read.selector

import io.github.amichne.kast.evidence.read.DecodedBasis
import io.github.amichne.kast.evidence.read.EvidenceCodec
import io.github.amichne.kast.evidence.read.GenerationField
import io.github.amichne.kast.evidence.read.decodeBasis
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

interface SelectorScopeDocumentFields {
    val sourceKinds: String
    val generatedSources: String
    val scope: String
    val scopeFile: String?
    val libraries: String?
    val constraints: SelectorConstraintsDocument?
}

/** One closed, versioned candidate payload; each variant carries only facts it has proved. */
@Serializable
sealed interface CandidateSelectorDocument {
    val root: String
    val generation: GenerationField?
    val live: LiveSelectorAuthorityDocument?

    @EvidenceCodec fun readBasis(): DecodedBasis<LiveSelectorAuthorityDocument> = decodeBasis(generation, live)

    @Serializable
    @SerialName("declaration")
    data class Declaration(
        override val root: String,
        @Serializable(with = GenerationField.Codec::class) override val generation: GenerationField? = null,
        override val live: LiveSelectorAuthorityDocument? = null,
        override val sourceKinds: String,
        override val generatedSources: String,
        override val scope: String,
        override val scopeFile: String? = null,
        override val libraries: String? = null,
        override val constraints: SelectorConstraintsDocument? = null,
        val kind: String,
        val name: String,
        val fileType: String,
        val file: String,
        val offset: Int,
    ) : CandidateSelectorDocument, SelectorScopeDocumentFields

    @Serializable
    @SerialName("range")
    data class Range(
        override val root: String,
        @Serializable(with = GenerationField.Codec::class) override val generation: GenerationField? = null,
        override val live: LiveSelectorAuthorityDocument? = null,
        val file: String,
        val startInclusive: Int,
        val endExclusive: Int,
        val readScope: SelectorReadScopeDocument? = null,
    ) : CandidateSelectorDocument
}

/** Fixed exact-selector token payload encoded by its compiler-generated serializer. */
@Serializable
data class ExactSelectorDocument(
    val root: String,
    @Serializable(with = GenerationField.Codec::class) val generation: GenerationField? = null,
    val live: LiveSelectorAuthorityDocument? = null,
    override val sourceKinds: String,
    override val generatedSources: String,
    override val scope: String,
    override val scopeFile: String? = null,
    override val libraries: String? = null,
    override val constraints: SelectorConstraintsDocument? = null,
    val fileType: String,
    val file: String,
    val start: Int,
    val end: Int,
    val name: String,
    val qualifiedIdentity: String?,
    val kind: String,
    val compilerSignature: String,
    val compilerIdentity: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val overload: String? = null,
    val fingerprint: String,
) : SelectorScopeDocumentFields {
    @EvidenceCodec fun readBasis(): DecodedBasis<LiveSelectorAuthorityDocument> = decodeBasis(generation, live)
}

/** Detached revision facts; no decoding constructor creates live read authority. */
@Serializable
data class LiveSelectorAuthorityDocument(
    val host: String,
    val epoch: Long,
    val contentView: String,
    val version: Int,
)

@Serializable data class SelectorConstraintPathDocument(val value: String, val containment: String)

@Serializable
data class SelectorConstraintsDocument(
    val directory: SelectorConstraintPathDocument? = null,
    val packageName: SelectorConstraintPathDocument? = null,
    val declarationKinds: List<String>? = null,
    val sourceSets: List<String>? = null,
)

/** Scope proof retained by range candidates; absent for exact-file scope. */
@Serializable
data class SelectorReadScopeDocument(
    override val sourceKinds: String,
    override val generatedSources: String,
    override val scope: String,
    override val scopeFile: String? = null,
    override val libraries: String? = null,
    override val constraints: SelectorConstraintsDocument? = null,
) : SelectorScopeDocumentFields
