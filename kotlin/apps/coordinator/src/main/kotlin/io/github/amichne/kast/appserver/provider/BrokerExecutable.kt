package io.github.amichne.kast.appserver.provider

import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

internal enum class BrokerExecutableFailure {
    UNAVAILABLE
}

@JvmInline
internal value class BrokerExecutable private constructor(val path: Path) {
    companion object {
        internal fun admit(candidate: Path): Refinement<BrokerExecutable, BrokerExecutableFailure> =
            try {
                val canonical = candidate.toRealPath()
                if (Files.isRegularFile(canonical, LinkOption.NOFOLLOW_LINKS) && Files.isExecutable(canonical)) {
                    Refinement.Refined(BrokerExecutable(canonical))
                } else {
                    Refinement.Rejected(BrokerExecutableFailure.UNAVAILABLE)
                }
            } catch (_: IOException) {
                Refinement.Rejected(BrokerExecutableFailure.UNAVAILABLE)
            } catch (_: SecurityException) {
                Refinement.Rejected(BrokerExecutableFailure.UNAVAILABLE)
            }
    }
}
