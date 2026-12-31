package io.github.amichne.kast.distribution.cli

/** What an import does with a snapshot that this machine already has. */
internal enum class ExistingSnapshot {
    REPLACE,
    KEEP,
}

internal sealed interface WorkspaceSeedSnapshotInstall<out F> {
    data object Installed : WorkspaceSeedSnapshotInstall<Nothing>

    /** A capture or a seed holds the snapshot; nothing was written. */
    data object Busy : WorkspaceSeedSnapshotInstall<Nothing>

    /** A snapshot that [ExistingSnapshot.KEEP] protects; nothing was written. */
    data object Occupied : WorkspaceSeedSnapshotInstall<Nothing>

    data class FillRejected<F>(val failure: F) : WorkspaceSeedSnapshotInstall<F>

    data class StoreRejected(val failure: ContainerFailure) : WorkspaceSeedSnapshotInstall<Nothing>
}
