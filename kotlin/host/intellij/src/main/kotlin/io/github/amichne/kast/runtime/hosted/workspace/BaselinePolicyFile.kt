package io.github.amichne.kast.runtime.hosted.workspace

import io.github.amichne.kast.distribution.contract.baseline.BaselinePolicy
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** The baseline policy that the repository keeps at its Gradle root. */
internal class BaselinePolicyFile(root: Path) {
    private val path: Path = root.resolve(BaselinePolicy.FILE)
    private val json = Json { ignoreUnknownKeys = true }

    /** Whether it asks for a Gradle model that another machine can use. */
    fun asksForPortableModel(): Boolean =
        try {
            json.decodeFromString<BaselinePolicy>(Files.readString(path)).gradleModel
        } catch (_: IOException) {
            false
        } catch (_: SerializationException) {
            // The commands that use the policy report the defect.
            false
        }

    /**
     * The policy without the reference of its baseline. The reference names the digest of a finished baseline, so a
     * repository can add it only after the import. A policy that this Kast does not know completely stays as it is.
     */
    fun withoutReference(): String {
        val text = Files.readString(path)
        return try {
            Json.encodeToString(Json.decodeFromString<BaselinePolicy>(text).copy(baseline = ""))
        } catch (_: SerializationException) {
            text
        }
    }
}
