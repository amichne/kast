@file:OptIn(io.github.amichne.kast.evidence.read.EvidenceCodec::class)

package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.evidence.read.CanonicalMaterial
import java.util.Base64

/** Snapshot-local declaration equality. This value cannot restore or broaden a scoped read capability. */
@JvmInline
value class CanonicalSymbolId private constructor(val value: String) {
    companion object {
        fun from(selector: SymbolSelector): CanonicalSymbolId {
            val canonical = CanonicalMaterial.build {
                utf8Field("symbol-id-v1")
                utf8Field(selector.lease.identity.workspaceRoot.value)
                utf8Field(selector.lease.identity.revisionKey)
                utf8Field(selector.file.stableValue)
                utf8Field(selector.range.startInclusive.toString())
                utf8Field(selector.range.endExclusive.toString())
                utf8Field(selector.kind.name)
                utf8Field(selector.compilerIdentity.value)
            }
            val digest = canonical.sha256()
            return CanonicalSymbolId("sym:" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest))
        }
    }
}
