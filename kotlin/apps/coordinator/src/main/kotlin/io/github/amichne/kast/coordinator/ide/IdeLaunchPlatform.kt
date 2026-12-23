package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.distribution.managed.ManagedHeadlessLaunch
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.platform.process.HostChild
import io.github.amichne.kast.platform.process.HostProcessPlatform
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure

internal interface IdeLaunchPlatform {
    fun executablePath(): Refinement<String, IdeLifecycleFailure> = Refinement.Refined("/usr/bin:/bin")

    fun startManaged(specification: ManagedHeadlessLaunch): Refinement<HostChild, IdeLifecycleFailure>

    data object Native : IdeLaunchPlatform {
        private val platform = HostProcessPlatform.current()

        override fun executablePath(): Refinement<String, IdeLifecycleFailure> =
            when (val selected = platform) {
                is Refinement.Rejected -> Refinement.Rejected(IdeLifecycleFailure.LAUNCH_FAILED)
                is Refinement.Refined -> Refinement.Refined(selected.value.executablePath)
            }

        override fun startManaged(specification: ManagedHeadlessLaunch): Refinement<HostChild, IdeLifecycleFailure> =
            when (val selected = platform) {
                is Refinement.Rejected -> Refinement.Rejected(IdeLifecycleFailure.LAUNCH_FAILED)
                is Refinement.Refined ->
                    when (val started = selected.value.start(specification)) {
                        is Refinement.Rejected -> Refinement.Rejected(IdeLifecycleFailure.LAUNCH_FAILED)
                        is Refinement.Refined -> started
                    }
            }
    }
}
