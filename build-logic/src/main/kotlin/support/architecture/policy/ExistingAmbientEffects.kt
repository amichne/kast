package support.architecture

/**
 * An ambient access is grandfathered only for a particular compiled reference in its declaring
 * source member. The inventory is reviewed alongside that owner. A removed call must retire
 * its entry even if a different method uses the same service.
 */
internal object ExistingAmbientEffects {
    const val header = "project\teffect\tcaller\tmethod\ttarget\tmember\tcallerDescriptor\ttargetDescriptor"

    sealed interface Review {
        data class Accepted(val remaining: Set<EffectObservation>) : Review
        data class Rejected(val issues: List<String>) : Review
    }

    fun reconcile(lines: List<String>, observations: Set<EffectObservation>): Review {
        if (lines.firstOrNull() != header) return Review.Rejected(listOf("Invalid ambient effect inventory header"))
        val observed = observations.asSequence().filter { it.effect.ambient() }.map(::identity).toSet()
        val declared = lines.drop(1)
        val problems = buildList {
            if (declared.sorted() != declared) add("The ambient effect inventory must be sorted")
            declared.groupingBy { it }.eachCount().forEach { (row, count) ->
                val project = row.substringBefore('\t')
                if (project == ModuleId.KERNEL.projectPath || project == ModuleId.EVIDENCE_READ.projectPath) {
                    add("Ambient effects cannot be authorized for $project")
                }
                if (count != 1) add("Repeated ambient effect: $row")
                if (row !in observed) add("Unused or invalid ambient effect: $row")
            }
        }
        if (problems.isNotEmpty()) return Review.Rejected(problems)
        val approved = declared.toSet()
        return Review.Accepted(
            observations.filterNotTo(linkedSetOf()) { it.effect.ambient() && identity(it) in approved },
        )
    }

    private fun ForbiddenEffect.ambient(): Boolean = when (this) {
        ForbiddenEffect.SYSTEM_CLOCK, ForbiddenEffect.PROCESS_ENVIRONMENT, ForbiddenEffect.DEFAULT_FILESYSTEM -> true
        else -> false
    }

    private fun identity(observation: EffectObservation): String = with(observation) {
        listOf(
            module.projectPath, effect.name, caller.owner.internalName, caller.name.value,
            target.owner.internalName, target.name.value, caller.descriptor.value, target.descriptor.value,
        ).joinToString("\t")
    }
}
