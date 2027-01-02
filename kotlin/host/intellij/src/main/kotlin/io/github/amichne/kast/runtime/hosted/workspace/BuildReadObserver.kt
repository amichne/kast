package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.diagnostic.Logger
import com.intellij.util.execution.ParametersListUtil
import java.io.IOException
import java.nio.file.Path
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Gives one import the init script that names the files the build reads, and takes its result. */
internal sealed interface BuildReadObserver {
    /** Arguments for Gradle, in the form of a command line. */
    val arguments: List<String>

    /** The result of the import. Ends this observer. */
    fun finish(): ObservedReads

    private class Scripted(private val directory: BuildReadDirectory) : BuildReadObserver {
        override val arguments = listOf("--init-script", ParametersListUtil.escape(directory.script.toString()))

        override fun finish(): ObservedReads =
            try {
                directory.results().map(::read).reduceOrNull(ObservedReads::plus) ?: NO_RESULT
            } catch (_: IOException) {
                NO_RESULT
            } finally {
                try {
                    directory.delete()
                } catch (failure: IOException) {
                    LOG.warn("kast_build_reads directory=LEFT", failure)
                }
            }
    }

    /** No import observes the build: another program imports it, or the script could not be written. */
    data object Absent : BuildReadObserver {
        override val arguments = emptyList<String>()

        override fun finish(): ObservedReads = NO_RESULT
    }

    companion object {
        private val NO_RESULT = ObservedReads.Unobserved(UnobservedCause.NO_RESULT)

        /** Writes the script, so it does not belong on the EDT. */
        fun start(storage: Path): BuildReadObserver =
            try {
                Scripted(BuildReadDirectory(storage))
            } catch (failure: IOException) {
                LOG.warn("kast_build_reads observer=ABSENT", failure)
                Absent
            }

        internal fun read(result: String): ObservedReads =
            try {
                Json.decodeFromString<ObservedReads>(result)
            } catch (_: SerializationException) {
                ObservedReads.Unobserved(UnobservedCause.DAMAGED)
            }

        private val LOG = Logger.getInstance(BuildReadObserver::class.java)
    }
}
