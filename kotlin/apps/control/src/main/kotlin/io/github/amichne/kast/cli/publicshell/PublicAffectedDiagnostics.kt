package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.appserver.query.PublicToolContract
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.presentToolRpcExit
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonObject

/** The UTF-16 range of one error diagnostic in its file, as Kast numbers the file. */
internal data class AffectedError(val startInclusive: Int, val endExclusive: Int)

/** What the compiler reported for one file. */
internal sealed interface AffectedDiagnosticRead {
    /** Every diagnostic of the file was read: these are its errors. */
    data class Checked(val errors: List<AffectedError>) : AffectedDiagnosticRead

    /** The check stopped early or did not analyze the whole file, so an error can be missing. */
    data object Qualified : AffectedDiagnosticRead

    /** The check was refused, or its reply is not a diagnostics document. */
    data object Rejected : AffectedDiagnosticRead
}

/** The compiler's diagnostics for one workspace file at a time. */
internal fun interface AffectedDiagnostics {
    fun check(file: String): AffectedDiagnosticRead
}

/** `kast diagnostic check --path FILE --max-diagnostics N` in the same installation as the queries. */
internal fun sessionDiagnostics(session: KastDirectToolSession): AffectedDiagnostics = AffectedDiagnostics { file ->
    val input = CliDiagnosticInput(file, AFFECTED_DIAGNOSTICS.toLong(), null, null, false)
    val arguments = flagJson.encodeToJsonElement(CliDiagnosticInput.serializer(), input).jsonObject
    when (
        val admitted = PublicToolContract.admit(PublicToolIdentity.CHECK_DIAGNOSTICS, arguments, session.queryCatalog)
    ) {
        is Refinement.Rejected -> AffectedDiagnosticRead.Rejected
        is Refinement.Refined ->
            affectedDiagnosticRead(
                presentToolRpcExit(admitted.value.identity.toolName, session.invokeAdmitted(admitted.value))
            )
    }
}

/** A file with more errors than this is qualified: the errors past the limit are not read. */
internal const val AFFECTED_DIAGNOSTICS = 1000

/** Only a complete document with exhaustive coverage proves that no error of the file is missing. */
internal fun affectedDiagnosticRead(reply: ToolRpcReply): AffectedDiagnosticRead =
    when (reply) {
        is ToolRpcReply.Complete ->
            when (val decoded = decode(reply.document, AffectedDiagnosticsDocument.serializer(), UNREADABLE)) {
                is Refinement.Rejected -> AffectedDiagnosticRead.Rejected
                is Refinement.Refined -> decoded.value.read()
            }
        is ToolRpcReply.Qualified -> AffectedDiagnosticRead.Qualified
        is ToolRpcReply.RejectedDocument,
        is ToolRpcReply.Rejected,
        is ToolRpcReply.Catalog -> AffectedDiagnosticRead.Rejected
    }

private val UNREADABLE = SitesRefusalReason.PAGE_UNREADABLE

private fun AffectedDiagnosticsDocument.read(): AffectedDiagnosticRead {
    if (status != AffectedDiagnosticsStatus.COMPLETE || coverage?.exhaustive != true)
        return AffectedDiagnosticRead.Qualified
    return AffectedDiagnosticRead.Checked(
        diagnostics
            .filter { it.severity == AffectedSeverity.ERROR }
            .map { AffectedError(it.location.range.startInclusive, it.location.range.endExclusive) }
    )
}

/** The fields of a `diagnostic.check` document that prove its errors. */
@Serializable
internal data class AffectedDiagnosticsDocument(
    val status: AffectedDiagnosticsStatus,
    val diagnostics: List<AffectedDiagnosticDocument>,
    val coverage: AffectedDiagnosticsCoverage? = null,
)

@Serializable
internal enum class AffectedDiagnosticsStatus {
    @SerialName("complete") COMPLETE,
    @SerialName("qualified") QUALIFIED,
}

@Serializable
internal data class AffectedDiagnosticDocument(
    val severity: AffectedSeverity,
    val location: AffectedDiagnosticLocation,
)

@Serializable
internal enum class AffectedSeverity {
    @SerialName("error") ERROR,
    @SerialName("warning") WARNING,
    @SerialName("info") INFO,
}

@Serializable internal data class AffectedDiagnosticLocation(val range: AffectedRangeDocument)

@Serializable internal data class AffectedDiagnosticsCoverage(val exhaustive: Boolean)
