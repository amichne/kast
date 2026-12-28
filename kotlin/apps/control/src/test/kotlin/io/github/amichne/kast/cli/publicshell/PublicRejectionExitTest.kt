package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.declarationKeyRejection
import io.github.amichne.kast.cli.direct.managedPreparationRejected
import io.github.amichne.kast.cli.direct.managedWorkspaceRejected
import io.github.amichne.kast.cli.rpc.ToolResults
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.presentToolRpcExit
import io.github.amichne.kast.coordinator.DaemonOperationFailure
import io.github.amichne.kast.coordinator.ide.HostFailure
import io.github.amichne.kast.distribution.contract.ContainerFailure
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.DeclarationKeyRejectionReason
import io.github.amichne.kast.protocol.contract.DiagnosticCheckRejection
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceRejectionReason
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QuerySourceRejectionReason
import io.github.amichne.kast.protocol.contract.SourceReadCause
import io.github.amichne.kast.protocol.contract.SourceReadFailureDetail
import io.github.amichne.kast.protocol.contract.SourceReadRejection
import io.github.amichne.kast.protocol.contract.SourceReferenceFailure
import io.github.amichne.kast.protocol.contract.SourceReferenceRole
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import io.github.amichne.kast.protocol.wire.presentation.canonicalDiagnosticRejectedDocument
import io.github.amichne.kast.protocol.wire.presentation.canonicalReadRejectedDocument
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Statuses 1 to 9 name an input or setup failure. Status 10 is only for an answer that Kast did not prove. */
class PublicRejectionExitTest {
    @Test
    fun `a query that names an unusable reference path or result exits as an input error`() {
        val rejections =
            listOf(
                reference(QueryReferenceRejectionReason.MALFORMED),
                reference(QueryReferenceRejectionReason.WRONG_KIND),
                reference(QueryReferenceRejectionReason.STALE_AUTHORITY),
                reference(QueryReferenceRejectionReason.REVALIDATION_EXPIRED),
                execution(QueryExecutionRejectionDocument.REFERENCE_STALE),
                execution(QueryExecutionRejectionDocument.DISCOVERY_DIRECTORY_ABSENT),
                execution(QueryExecutionRejectionDocument.RESULT_UNAVAILABLE),
                execution(QueryExecutionRejectionDocument.RESULT_STALE_BASIS),
                execution(QueryExecutionRejectionDocument.RESULT_CURSOR_OUT_OF_RANGE),
                QueryRunRejection.SourceRejected(
                    QueryDeclarationKindDocument.CONSTRUCTOR,
                    QuerySourceRejectionReason.UNSUPPORTED_DECLARATION_KIND,
                ),
                declarationKeyRejection(DeclarationKeyRejectionReason.NOT_FOUND),
                declarationKeyRejection(DeclarationKeyRejectionReason.AMBIGUOUS),
            )
        for (rejection in rejections) assertEquals(2, query(rejection), rejection.toString())
    }

    @Test
    fun `a query whose answer is not proved keeps status 10`() {
        val rejections =
            listOf(
                reference(QueryReferenceRejectionReason.REVALIDATION_TIME_LIMIT_REACHED),
                reference(QueryReferenceRejectionReason.REVALIDATION_WORKSPACE_NOT_READY),
                execution(QueryExecutionRejectionDocument.INVOCATION_TIME_LIMIT),
                execution(QueryExecutionRejectionDocument.RIGHT_INPUT_INCOMPLETE),
                execution(QueryExecutionRejectionDocument.INTERNAL_CONTRACT_VIOLATION),
                QueryRunRejection.WorkspaceNotReady,
                declarationKeyRejection(DeclarationKeyRejectionReason.SEARCH_INCOMPLETE),
            )
        for (rejection in rejections) assertEquals(10, query(rejection), rejection.toString())
        val expired = execution(QueryExecutionRejectionDocument.INVOCATION_TIME_LIMIT)
        assertEquals(124, query(expired, PublicElapsedGrant.EXPLICIT))
    }

    @Test
    fun `a source read separates an unusable reference from an unproved answer`() {
        fun reference(reason: SourceReferenceFailure): SourceReadCause =
            SourceReadFailureDetail.ReferenceRejected(SourceReferenceRole.SYMBOL, reason)
        val expected =
            listOf(
                reference(SourceReferenceFailure.MALFORMED) to 2,
                reference(SourceReferenceFailure.STALE_AUTHORITY) to 2,
                SourceReadRejection.CANDIDATE_STALE to 2,
                SourceReadRejection.CONTINUATION_UNAVAILABLE to 2,
                reference(SourceReferenceFailure.REVALIDATION_WORK_LIMIT_REACHED) to 10,
                SourceReadRejection.WORKSPACE_NOT_READY to 10,
                SourceReadRejection.DOCUMENT_DIRTY to 10,
                SourceReadRejection.CONTRACT_VIOLATION to 10,
            )
        for ((cause, exit) in expected) assertEquals(
            exit,
            exit(CanonicalOperation.SOURCE_READ, canonicalReadRejectedDocument(cause)),
            cause.toString(),
        )
    }

    @Test
    fun `a diagnostic check of an absent path exits as an input error and asks for a corrected request`() {
        val document = canonicalDiagnosticRejectedDocument(DiagnosticCheckRejection.SCOPE_PATH_ABSENT)
        assertEquals(2, exit(CanonicalOperation.DIAGNOSTIC_CHECK, document))
        val action = Json.parseToJsonElement(document.value).jsonObject.getValue("next_action")
        assertEquals("CORRECT_REQUEST", action.jsonPrimitive.content)
    }

    @Test
    fun `a diagnostic check separates an unusable path from an unproved answer`() {
        val expected =
            listOf(
                DiagnosticCheckRejection.SCOPE_REJECTED to 2,
                DiagnosticCheckRejection.SCOPE_EMPTY to 2,
                DiagnosticCheckRejection.STALE_CONTINUATION to 2,
                DiagnosticCheckRejection.SCOPE_UNAVAILABLE to 10,
                DiagnosticCheckRejection.SCOPE_LIMIT_EXCEEDED to 10,
                DiagnosticCheckRejection.WORKSPACE_NOT_READY to 10,
            )
        for ((reason, exit) in expected) assertEquals(
            exit,
            exit(CanonicalOperation.DIAGNOSTIC_CHECK, canonicalDiagnosticRejectedDocument(reason)),
            reason.name,
        )
    }

    @Test
    fun `each managed rejection has one runtime status in its document and its process result`() {
        val rejections =
            ContainerFailure.entries.map { managedWorkspaceRejected(DaemonOperationFailure.ManagedWorkspace(it)) } +
                managedPreparationRejected(DaemonOperationFailure.Host(HostFailure.HOST_UNAVAILABLE))
        for (rejection in rejections) {
            val reply = presentToolRpcExit(PublicToolIdentity.QUERY_SYMBOLS, rejection)
            assertEquals(4, rejection.code, rejection.document.value)
            assertEquals(rejection.code, classifyPublicReply(reply).code, rejection.document.value)
            assertEquals(rejection.code, preparePublicReply(reply).withRuntimeExit(rejection).exit.code)
        }
    }

    private fun reference(reason: QueryReferenceRejectionReason) =
        QueryRunRejection.ReferenceRejected((ProtocolOffset.parse(0) as Refinement.Refined).value, reason)

    private fun execution(reason: QueryExecutionRejectionDocument) = QueryRunRejection.ExecutionRejected(reason)

    private fun query(rejection: QueryRunRejection, grant: PublicElapsedGrant = PublicElapsedGrant.ABSENT): Int {
        val projected = CanonicalQueryCliDocuments.project(OperationOutcome.Rejected(rejection))
        return exit(CanonicalOperation.QUERY_RUN, (projected as ProjectedOperationOutcome.Rejected).document, grant)
    }

    /** The reply passes the packaged result schema before the shell classifies it. */
    private fun exit(
        operation: CanonicalOperation,
        document: CanonicalJsonDocument,
        grant: PublicElapsedGrant = PublicElapsedGrant.ABSENT,
    ): Int {
        val reply =
            presentToolRpcExit(CliExit.OperationRejected(document)) { ToolResults.validatesOperation(operation, it) }
        assertEquals(ToolRpcReply.RejectedDocument::class, reply::class, reply.toString())
        return classifyPublicReply(reply, grant).code
    }
}
