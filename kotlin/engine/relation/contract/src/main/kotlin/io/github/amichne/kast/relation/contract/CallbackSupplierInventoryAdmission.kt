package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.evidence.read.CanonicalMaterial

internal fun CallbackSupplierInventoryEvidence.admits(
    formal: CallbackParameterIdentity,
    domain: RelationScopeFingerprint,
): Boolean =
    when (this) {
        is CallbackSupplierInventoryEvidence.Unavailable -> true
        is CallbackSupplierInventoryEvidence.Exhaustive -> inventory.root == formal && inventory.domain == domain
    }

internal fun CallbackSupplierInventoryEvidence.canonicalProjection(): CanonicalMaterial =
    when (this) {
        is CallbackSupplierInventoryEvidence.Unavailable ->
            CanonicalMaterial.build { append("UNAVAILABLE:${cause.name}") }
        is CallbackSupplierInventoryEvidence.Exhaustive ->
            CanonicalMaterial.build {
                utf16Field("EXHAUSTIVE")
                utf16Field(inventory.root.canonicalProjection())
                utf16Field(inventory.domain.value)
                utf16Field(inventory.partitions.size.toString())
                for (partition in inventory.partitions) {
                    utf16Field(partition.formal.canonicalProjection())
                    utf16Field(partition.incoming.size.toString())
                    partition.incoming.forEach { utf16Field(it.canonicalProjection()) }
                    utf16Field(partition.suppliers.size.toString())
                    partition.suppliers.forEach { utf16Field(it.canonicalProjection()) }
                    utf16Field(partition.ownerBindings.size.toString())
                    partition.ownerBindings.forEach { utf16Field(it.canonicalProjection()) }
                }
            }
    }
