package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.baseline.BaselineComponentKind
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path

/** One private request of the Go Control, as its argument vector names it. */
internal sealed interface BaselineRequest {
    val workspace: Path

    /** Which paths, platform and Gradle does this checkout have? */
    data class Describe(override val workspace: Path) : BaselineRequest

    /** Which components of the manifest in [document] fit, when a replacement releases each [free] kind? */
    data class Assess(
        override val workspace: Path,
        val document: Path,
        val free: Set<BaselineComponentKind> = emptySet(),
    ) : BaselineRequest

    /** What is the manifest for the packed components in [document]? */
    data class Compose(override val workspace: Path, val document: Path) : BaselineRequest

    /** Install the index archive [document], which expands to [expandedBytes], for new workspaces. */
    data class Import(
        override val workspace: Path,
        val document: Path,
        val expandedBytes: Long,
        val existing: ExistingSnapshot,
    ) : BaselineRequest

    /** Who prevents a replacement of the files in this [scope]? */
    data class Vacate(override val workspace: Path, val mode: VacancyMode, val scope: VacancyScope) : BaselineRequest

    /** Remove the workspace of this checkout, so that the next one starts from the saved index. */
    data class Retire(override val workspace: Path) : BaselineRequest

    /** Remove the saved index that an undone replacement imported. */
    data class Discard(override val workspace: Path) : BaselineRequest

    /** What did IntelliJ index again in this checkout's workspace? */
    data class Indexing(override val workspace: Path) : BaselineRequest

    companion object {
        fun parse(arguments: List<String>): BaselineRequest {
            val operands = arguments.drop(2).iterator()
            fun next(): String = if (operands.hasNext()) operands.next() else throw invalid
            val request =
                when (arguments.getOrNull(1)) {
                    "describe" -> Describe(path(next()))
                    "indexing" -> Indexing(path(next()))
                    "assess" ->
                        Assess(path(next()), path(next()), operands.asSequence().map { named(KINDS, it) }.toSet())
                    "compose" -> Compose(path(next()), path(next()))
                    "import" ->
                        Import(
                            workspace = path(next()),
                            document = path(next()),
                            expandedBytes = size(next()),
                            existing = named(EXISTING, next()),
                        )
                    "vacate" -> Vacate(path(next()), named(MODES, next()), named(SCOPES, next()))
                    "retire" -> Retire(path(next()))
                    "discard" -> Discard(path(next()))
                    else -> throw invalid
                }
            return if (operands.hasNext()) throw invalid else request
        }

        private val KINDS = BaselineComponentKind.entries.associateBy { it.name }
        private val EXISTING = mapOf("keep" to ExistingSnapshot.KEEP, "replace" to ExistingSnapshot.REPLACE)
        private val MODES = mapOf("check" to VacancyMode.CHECK, "stop" to VacancyMode.STOP)
        private val SCOPES = mapOf("workspace" to VacancyScope.WORKSPACE, "gradle-home" to VacancyScope.GRADLE_HOME)

        private fun <T> named(values: Map<String, T>, argument: String): T = values[argument] ?: throw invalid

        private val invalid
            get() = ManagementRejected("baseline-protocol", "invalid request")

        private fun size(argument: String): Long =
            argument.toLongOrNull()?.takeIf { it >= 0 } ?: throw ManagementRejected("baseline-protocol", "invalid size")

        private fun path(argument: String): Path =
            when (val admitted = absoluteNormalPath(argument)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> throw ManagementRejected("baseline-protocol", "invalid path")
            }
    }
}
