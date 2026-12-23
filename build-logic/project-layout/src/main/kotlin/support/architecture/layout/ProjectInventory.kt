package support.architecture.layout

import support.architecture.ModuleRole

/** The physical directory may have no segments in common with the logical ID. */
class ProjectInventory private constructor(
    val directories: Map<String, String>,
    val modules: List<ProductionProject>,
    val boundaries: Map<String, ProductionProject>,
) {
    data class ProductionProject(
        val id: String,
        val directory: String,
        val capability: String,
        val role: ModuleRole,
    )

    companion object {
        private const val HEADER = "kind\tid\tdirectory\tcapability\trole"
        private val projectId = Regex("(:[a-z][a-z0-9-]*)+")
        private val directoryName = Regex("[A-Za-z][A-Za-z0-9-]*(/[A-Za-z][A-Za-z0-9-]*)*")
        private val capabilityName = Regex("[a-z][a-z0-9-]*")
        private val boundaryRoles = setOf(
            ModuleRole.KERNEL, ModuleRole.CONTRACT, ModuleRole.COORDINATOR, ModuleRole.CLI, ModuleRole.IDE_HOST,
        )

        fun parse(text: String): ProjectInventory {
            val lines = text.removeSuffix("\n").removeSuffix("\r").lines()
            require(lines.first() == HEADER) { "Invalid gradle/projects.tsv header" }
            val directories = linkedMapOf<String, String>()
            val parents = mutableSetOf<String>()
            val modules = mutableListOf<ProductionProject>()
            val boundaries = mutableMapOf<String, ProductionProject>()
            for ((index, row) in lines.drop(1).withIndex()) {
                val cells = row.split('\t')
                require(cells.size == 5) { "Invalid gradle/projects.tsv row ${index + 2}" }
                val (kind, id, directory, capability, roleName) = cells
                require(projectId.matches(id)) { "Invalid project $id" }
                require(directoryName.matches(directory)) { "Invalid directory for $id: $directory" }
                checkReservedSegments(id, directory)
                require(id !in directories) { "Duplicate project $id" }
                require(directory !in directories.values) { "Duplicate directory $directory" }
                directories[id] = directory
                if (kind == "parent") {
                    require(capability == "-" && roleName == "-") { "Grouping project $id cannot own a capability" }
                    parents += id
                    continue
                }
                require(kind == "boundary" || kind == "member") { "Invalid kind $kind for $id" }
                require(capabilityName.matches(capability)) { "Invalid capability for $id" }
                val role = requireNotNull(ModuleRole.entries.find { it.name == roleName }) { "Invalid role for $id" }
                val module = ProductionProject(id, directory, capability, role)
                modules += module
                if (kind == "boundary") {
                    require(role in boundaryRoles) { "Invalid boundary role $role for $id" }
                    require(boundaries.put(capability, module) == null) { "Expected one boundary for $capability" }
                }
            }
            require(modules.isNotEmpty()) { "No production projects" }
            val requiredParents = directories.keys.map { it.substringBeforeLast(':') }.filter { it.isNotEmpty() }.toSet()
            require(requiredParents == parents) {
                "Missing parents ${requiredParents - parents}, unused parents ${parents - requiredParents}"
            }
            for (module in modules) {
                require(module.capability in boundaries) { "Expected one boundary for ${module.capability}" }
            }
            return ProjectInventory(directories, modules, boundaries)
        }

        internal fun checkReservedSegments(id: String, directory: String) {
            require("build" !in id.split(':')) { "Reserved project name 'build' in $id" }
            require("build" !in directory.split('/')) { "Reserved output directory in $id at $directory" }
        }
    }
}
