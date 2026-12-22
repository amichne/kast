package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.InstalledBuildIdentity
import io.github.amichne.kast.distribution.contract.ManagementRoot
import io.github.amichne.kast.distribution.contract.UpdatePolicy
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path
import kotlinx.serialization.Serializable

internal const val PRODUCT_MANAGEMENT_SCHEMA_VERSION = 3

/** Schema 3 retains the complete product identity; legacy projections are never written back to it. */
@Serializable
internal data class ProductManagementReceipt(
    val schemaVersion: Int,
    val installationRoot: String,
    val executable: String,
    val executableSha256: String,
    val product: InstalledProductReference,
) {
    fun refine(): ManagementReceipt {
        val identity =
            InstalledBuildIdentity(
                product.releaseTag,
                product.publicVersion ?: product.version,
                product.sourceRevision,
                product.sourceTree,
                if (product.publicVersion == null) product.sourceRevision else null,
            )
        val policy =
            when (product.policy) {
                ProductSelectionPolicy.TrackStable -> UpdatePolicy.TrackStable
                ProductSelectionPolicy.TrackMain -> UpdatePolicy.TrackMain
                ProductSelectionPolicy.PinnedBuild -> UpdatePolicy.PinnedBuild(identity)
            }
        return ManagementReceipt(
            schemaVersion,
            installationRoot,
            executable,
            executableSha256,
            if (product.publicVersion == null) ReleaseChannel.DEVELOPER else ReleaseChannel.STABLE,
            policy,
            identity,
            product,
        )
    }
}

internal fun validManagementProduct(root: Path, receipt: ManagementReceipt): Boolean {
    val installation = ManagementRoot.of(root).management.installation
    val platform =
        when (val current = ContainerPlatform.current()) {
            is Refinement.Rejected -> return false
            is Refinement.Refined -> current.value
        }
    return when (val selected = InstalledProductSelection.read(installation, platform)) {
        is Refinement.Rejected -> false
        is Refinement.Refined -> selected.value.reference == receipt.product
    }
}
