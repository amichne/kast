package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.core.CanonicalWorkspaceDirectory
import java.security.MessageDigest

@JvmInline
internal value class CoordinatorWorkspaceId private constructor(val value: String) {
    companion object {
        fun derive(root: CanonicalWorkspaceDirectory): CoordinatorWorkspaceId =
            CoordinatorWorkspaceId(
                MessageDigest.getInstance("SHA-256")
                    .digest(root.path.toString().toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
            )
    }
}
