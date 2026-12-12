package support.architecture

/**
 * Only document bindings and canonical preimage writers reviewed for that role can opt in to
 * an evidence codec. JVM descriptors identify overloaded methods. Compiler-generated bodies
 * are attributed to their declaring source members by the regular JVM scanner.
 */
internal class EvidenceCodecs(private val codecs: Set<JvmMember>) {
    private val observed = linkedSetOf<String>()
    private val owners = codecs.mapTo(hashSetOf()) { it.owner }

    fun record(module: ModuleId, caller: JvmMember, target: JvmMember) {
        if (module == ModuleId.EVIDENCE_READ || target.owner !in owners || target !in codecs) return
        observed += identity(module, caller, target)
    }

    fun issues(declarations: List<String>): List<String> {
        if (declarations.firstOrNull() != header) return listOf("Missing evidence codec header")
        val rows = declarations.drop(1)
        return buildList {
            if (codecs.isEmpty()) add("No evidence codec annotations found")
            if (rows.isEmpty()) add("No evidence document bindings declared")
            if (rows.sorted().distinct() != rows) add("Evidence codec bindings must be sorted and unique")
            for (row in rows - observed) add("Unused evidence codec binding $row")
            for (use in (observed - rows.toSet()).sorted()) add("Unauthorized evidence codec use $use")
        }
    }

    companion object {
        const val header = "project\tcaller\tmethod\tcodec\toperation\tcallerDescriptor\tcodecDescriptor"

        fun identity(module: ModuleId, caller: JvmMember, target: JvmMember) = listOf(
            module.projectPath, caller.owner.internalName, caller.name.value,
            target.owner.internalName, target.name.value,
            caller.descriptor.value, target.descriptor.value,
        ).joinToString("\t")
    }
}
