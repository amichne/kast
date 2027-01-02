package io.github.amichne.kast.coordinator

import io.github.amichne.kast.distribution.managed.ControlInventoryAdmission
import io.github.amichne.kast.distribution.managed.ControlPayloadInventory
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path

/** Release gate uses the actual runtime owner without creating a state directory. */
object ControlDistributionAdmissionMain {
    @JvmStatic
    fun main(arguments: Array<String>) {
        val root = Path.of(arguments.single()).toRealPath()
        val inventory = ControlPayloadInventory.admit(root)
        check(inventory is ControlInventoryAdmission.Admitted) { "release inventory rejected: $inventory" }
        check(
            CoordinatorInstallationState.admitSemantic(root, CoordinatorServiceGeneration.fresh()) is Refinement.Refined
        ) {
            "release runtime identity admission rejected"
        }
        println(
            "Control release admitted: entries=${inventory.traversedEntries}, " +
                "files=${inventory.files.size}, bytes=${inventory.bytes}"
        )
    }
}
