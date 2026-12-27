package io.github.amichne.kast.query.contract

import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationReadPosition
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.relation.contract.ValueCapturedAssignment
import io.github.amichne.kast.relation.contract.ValueDeclarationIdentity
import io.github.amichne.kast.relation.contract.ValueExecutionIdentity
import io.github.amichne.kast.relation.contract.ValueExecutionOwner
import io.github.amichne.kast.relation.contract.ValueFlowStep
import io.github.amichne.kast.relation.contract.ValueInvocation
import io.github.amichne.kast.relation.contract.ValueLocalVersion
import io.github.amichne.kast.relation.contract.ValueLoopIteration
import io.github.amichne.kast.relation.contract.ValueLoopProtocol
import io.github.amichne.kast.relation.contract.ValueLoopResult
import io.github.amichne.kast.relation.contract.ValueLoopTransfer
import io.github.amichne.kast.relation.contract.ValueRole
import io.github.amichne.kast.relation.contract.ValueSite
import io.github.amichne.kast.relation.contract.ValueSiteIdentity
import io.github.amichne.kast.relation.contract.ValueSourceTransfer
import io.github.amichne.kast.relation.contract.ValueTransfer
import io.github.amichne.kast.relation.contract.ValueTransferEvidence
import io.github.amichne.kast.symbol.contract.CanonicalCompilerReceiver
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.ExactDeclarationQualifiedIdentity
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.symbol.contract.SymbolSearchScope

internal fun RelationEndpoint.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        // Strong authority and opaque imported model belong to the admitted epoch owner, not each detached endpoint.
        g.node(lease) { 0L }
            .saturatedAdd(valueIdentity.storageBytes(g))
            .saturatedAdd(g.node(file) { g.text(file.stableValue) })
            .saturatedAdd(g.text(name.value))
            .saturatedAdd(g.text(compilerIdentity.value))
            .saturatedAdd(g.text(fingerprint.value))
            .saturatedAdd(scope.storageBytes(g))
            .saturatedAdd(constraints.storageBytes(g))
            .saturatedAdd(signature.storageBytes(g))
            .saturatedAdd(g.node(range) { 0L })
            .saturatedAdd(
                g.node(qualifiedIdentity) {
                    when (val identity = qualifiedIdentity) {
                        is ExactDeclarationQualifiedIdentity.Available -> g.text(identity.value)
                        ExactDeclarationQualifiedIdentity.Unavailable -> 0L
                    }
                }
            )
            .saturatedAdd(
                when (this) {
                    is RelationEndpoint.Subject -> g.node(selector) { g.text(selector.fingerprint.value) }
                    is RelationEndpoint.Resolved -> g.node(evidence) { 0L }
                }
            )
    }

internal fun CanonicalCompilerSignature.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        when (val address = declarationAddress) {
            is io.github.amichne.kast.symbol.contract.CompilerDeclarationAddress.Qualified ->
                g.text(address.identity.value)
            is io.github.amichne.kast.symbol.contract.CompilerDeclarationAddress.Local ->
                g.node(address.address) {
                    g.text(address.address.file.stableValue)
                        .saturatedAdd(g.text(address.address.ownerIdentity.value))
                        .saturatedAdd(g.node(address.address.range) { 0L })
                        .saturatedAdd(g.node(address.address.ownerRange) { 0L })
                        .saturatedAdd(g.collection(address.address.lexicalOwners) { g.node(it) { 0L } })
                }
        }.saturatedAdd(
            when (this) {
                is io.github.amichne.kast.symbol.contract.CanonicalCompilerCallableSignature ->
                    receiver
                        .storageBytes(g)
                        .saturatedAdd(g.collection(contextReceivers) { g.text(it.value) })
                        .saturatedAdd(g.collection(valueParameters) { g.text(it.value) })
                        .saturatedAdd(
                            if (this is CanonicalCompilerSignature.LocalFunction) g.text(returnType.value) else 0L
                        )
                is CanonicalCompilerSignature.Property ->
                    receiver
                        .storageBytes(g)
                        .saturatedAdd(g.collection(contextReceivers) { g.text(it.value) })
                        .saturatedAdd(g.text(returnType.value))
                is CanonicalCompilerSignature.LocalProperty -> g.text(returnType.value)
                is CanonicalCompilerSignature.AnonymousObject -> g.collection(supertypes) { g.text(it.value) }
                is CanonicalCompilerSignature.LocalClass -> g.collection(supertypes) { g.text(it.value) }
                is CanonicalCompilerSignature.ClassLike,
                is CanonicalCompilerSignature.EnumEntry,
                is CanonicalCompilerSignature.TypeAlias -> 0L
            }
        )
    }

private fun CanonicalCompilerReceiver.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        when (this) {
            CanonicalCompilerReceiver.Absent -> 0L
            is CanonicalCompilerReceiver.Present -> g.text(type.value)
        }
    }

internal fun SymbolSearchScope.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        when (this) {
            is SymbolSearchScope.ExactFile -> g.text(file.value)
            is SymbolSearchScope.Module -> g.text(module.value)
            is SymbolSearchScope.SourceSet ->
                g.node(project) {
                        g.text(project.buildRoot.value).saturatedAdd(g.text(project.projectPath.value))
                    }
                    .saturatedAdd(g.text(sourceSet.value))
            is SymbolSearchScope.GradleProject ->
                g.node(project) {
                    g.text(project.buildRoot.value).saturatedAdd(g.text(project.projectPath.value))
                }
            is SymbolSearchScope.Workspace -> 0L
        }
    }

internal fun SymbolDiscoveryConstraints.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        (directory?.let { g.node(it) { g.text(it.directory.value) } } ?: 0L)
            .saturatedAdd(packageName?.let { g.node(it) { g.text(it.packageName.value) } } ?: 0L)
            .saturatedAdd(
                declarationKinds?.let { g.node(it) { g.collection(it.values) { kind -> g.node(kind) { 0L } } } } ?: 0L
            )
            .saturatedAdd(sourceSets.storageBytes(g))
    }

private fun SymbolDiscoverySourceSets.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        when (this) {
            SymbolDiscoverySourceSets.All -> 0L
            is SymbolDiscoverySourceSets.Exact -> g.collection(values) { g.text(it.value) }
        }
    }

internal fun RelationSearchBoundary.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        when (this) {
            RelationSearchBoundary.RETAINED_SUBJECT,
            RelationSearchBoundary.WORKSPACE_EXPANSION,
            RelationSearchBoundary.WORKSPACE_SOURCES -> 0L
            is RelationSearchBoundary.Explicit ->
                scope
                    .storageBytes(g)
                    .saturatedAdd(directory?.let { g.node(it) { g.text(it.directory.value) } } ?: 0L)
                    .saturatedAdd(sourceSets.storageBytes(g))
                    .saturatedAdd(packageName?.let { g.node(it) { g.text(it.packageName.value) } } ?: 0L)
        }
    }

internal fun ValueSite.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        enclosing
            .storageBytes(g)
            .saturatedAdd(role.storageBytes(g))
            .saturatedAdd(g.node(range) { 0L })
            .saturatedAdd(identity.storageBytes(g))
            .saturatedAdd(executionOwner.storageBytes(g))
            .saturatedAdd(valuePath.storageBytes(g))
            .saturatedAdd(callStack.storageBytes(g))
            .saturatedAdd(conditions.storageBytes(g))
            .saturatedAdd(localVersion.storageBytes(g))
            .saturatedAdd(g.node(basis) { 0L })
    }

internal fun ValueRole.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        when (this) {
            is ValueRole.StringConversionResult -> invocation.storageBytes(g)
            is ValueRole.LoopResult -> result.storageBytes(g)
            is ValueRole.Argument -> call.storageBytes(g)
            is ValueRole.Receiver -> call.storageBytes(g).saturatedAdd(g.node(kind) { 0L })
            is ValueRole.Formal -> position.storageBytes(g)
            ValueRole.ExpressionResult,
            ValueRole.LocalBinding,
            ValueRole.LocalRead,
            ValueRole.Return,
            ValueRole.PropertyAssignment -> 0L
        }
    }

internal fun ValueInvocation.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        enclosing
            .storageBytes(g)
            .saturatedAdd(callable.storageBytes(g))
            .saturatedAdd(signature.storageBytes(g))
            .saturatedAdd(executionOwner.storageBytes(g))
            .saturatedAdd(g.node(range) { 0L })
            .saturatedAdd(g.node(basis) { 0L })
            .saturatedAdd(
                g.node(identity) {
                    identity.owner
                        .storageBytes(g)
                        .saturatedAdd(identity.callable.storageBytes(g))
                        .saturatedAdd(identity.execution.storageBytes(g))
                        .saturatedAdd(g.node(identity.basis) { 0L })
                        .saturatedAdd(g.node(identity.range) { 0L })
                }
            )
    }

internal fun ValueSiteIdentity.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        owner
            .storageBytes(g)
            .saturatedAdd(g.node(basis) { 0L })
            .saturatedAdd(role.storageBytes(g))
            .saturatedAdd(execution.storageBytes(g))
            .saturatedAdd(valuePath.storageBytes(g))
            .saturatedAdd(callStack.storageBytes(g))
            .saturatedAdd(conditions.storageBytes(g))
            .saturatedAdd(localVersion.storageBytes(g))
            .saturatedAdd(g.node(range) { 0L })
    }

internal fun ValueLocalVersion.storageBytes(g: QueryImpactRetainedGraph): Long =
    when (this) {
        ValueLocalVersion.Unversioned -> 0L
        is ValueLocalVersion.Defined ->
            g.node(this) {
                execution
                    .storageBytes(g)
                    .saturatedAdd(g.node(declaration) { 0L })
                    .saturatedAdd(g.node(block) { 0L })
                    .saturatedAdd(g.node(definition) { 0L })
                    .saturatedAdd(g.node(rhs) { 0L })
                    .saturatedAdd(
                        when (val write = origin) {
                            ValueLocalVersion.Origin.StraightLine -> 0L
                            is ValueCapturedAssignment -> g.node(write) { write.capturedBytes(g) }
                        }
                    )
                    .saturatedAdd(
                        g.node(end) {
                            when (val limit = end) {
                                is ValueLocalVersion.End.BlockEnd -> g.node(limit.range) { 0L }
                                is ValueLocalVersion.End.CapturedWrite ->
                                    g.node(limit.write) { limit.write.capturedBytes(g) }
                                is ValueLocalVersion.End.NextWrite ->
                                    g.node(limit.range) { 0L }.saturatedAdd(g.node(limit.rhs) { 0L })
                            }
                        }
                    )
            }
    }

private fun ValueCapturedAssignment.capturedBytes(g: QueryImpactRetainedGraph): Long =
    producer.storageBytes(g).saturatedAdd(g.node(declaration) { 0L }).saturatedAdd(g.node(assignment) { 0L })

internal fun ValueDeclarationIdentity.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        g.text(compiler.value)
            .saturatedAdd(g.node(file) { g.text(file.stableValue) })
            .saturatedAdd(g.node(range) { 0L })
    }

internal fun ValueExecutionIdentity.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        host.storageBytes(g).saturatedAdd(g.node(basis) { 0L }).saturatedAdd(context.storageBytes(g))
    }

internal fun ValueExecutionOwner.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        enclosing.storageBytes(g).saturatedAdd(identity.storageBytes(g))
    }

internal fun ValueTransfer.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        source
            .storageBytes(g)
            .saturatedAdd(target.storageBytes(g))
            .saturatedAdd(
                g.node(evidence) {
                    when (val proof = evidence) {
                        is ValueLoopTransfer ->
                            proof.iteration.storageBytes(g).saturatedAdd(g.node(proof.receiverKind) { 0L })
                        is ValueCapturedAssignment -> proof.capturedBytes(g)
                        is ValueSourceTransfer -> proof.operation.storageBytes(g)
                        is io.github.amichne.kast.relation.contract.ValueJavaIntDivision ->
                            g.node(proof.inputRange) { 0L }
                                .saturatedAdd(g.node(proof.divisorRange) { 0L })
                                .saturatedAdd(g.node(proof.resultRange) { 0L })
                                .saturatedAdd(proof.execution.storageBytes(g))
                                .saturatedAdd(proof.callStack.storageBytes(g))
                        is io.github.amichne.kast.relation.contract.ValueIntArithmetic ->
                            g.node(proof.callable) {
                                    g.text(proof.callable.compilerIdentity.value)
                                        .saturatedAdd(g.text(proof.callable.moduleName.value))
                                        .saturatedAdd(g.text(proof.callable.signature.canonicalEncoding().value))
                                }
                                .saturatedAdd(g.node(proof.inputRange) { 0L })
                                .saturatedAdd(g.node(proof.resultRange) { 0L })
                                .saturatedAdd(proof.execution.storageBytes(g))
                        ValueTransferEvidence.Direct,
                        is io.github.amichne.kast.relation.contract.ValueStringContent,
                        is ValueTransferEvidence.NormalBranchResult -> proof.retainedBytes
                    }
                }
            )
    }

internal fun ValueLoopProtocol.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        iterator.storageBytes(g).saturatedAdd(hasNext.storageBytes(g)).saturatedAdd(next.storageBytes(g))
    }

internal fun ValueLoopIteration.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        protocol.storageBytes(g)
    }

internal fun ValueLoopResult.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        when (this) {
            is ValueLoopResult.Iterator -> protocol.storageBytes(g)
            is ValueLoopResult.Element -> iteration.storageBytes(g)
        }
    }

internal fun ValueFlowStep.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        source
            .storageBytes(g)
            .saturatedAdd(domain.storageBytes(g))
            .saturatedAdd(g.receiptStorage(receipts))
            .saturatedAdd(g.collection(transfers) { it.storageBytes(g) })
            .saturatedAdd(g.collection(reviewedTransfers) { it.storageBytes(g) })
            .saturatedAdd(g.collection(obligations) { it.storageBytes(g) })
            .saturatedAdd(
                g.collection(stringConstructions) { record ->
                    g.node(record) {
                        record.source
                            .storageBytes(g)
                            .saturatedAdd(g.node(record.templateRange) { 0L })
                            .saturatedAdd(g.node(record.entryRange) { 0L })
                            .saturatedAdd(g.node(record.inputRange) { 0L })
                    }
                }
            )
    }

internal fun RelationRequest.storageBytes(g: QueryImpactRetainedGraph): Long =
    g.node(this) {
        subject
            .storageBytes(g)
            .saturatedAdd(boundary.storageBytes(g))
            .saturatedAdd(searchScope.storageBytes(g))
            .saturatedAdd(searchConstraints.storageBytes(g))
            .saturatedAdd(g.text(scopeFingerprint.value))
            .saturatedAdd(g.node(budget) { g.node(budget.resources) { 0L } })
            .saturatedAdd(
                g.node(position) {
                    when (val current = position) {
                        RelationReadPosition.Start -> 0L
                        is RelationReadPosition.Resume ->
                            g.node(current.continuation) {
                                g.node(current.continuation.providerState) {
                                        current.continuation.providerState.retainedBytes
                                    }
                                    .saturatedAdd(
                                        g.collection(current.continuation.retainedLimitations) { g.node(it) { 0L } }
                                    )
                                    .saturatedAdd(g.text(current.continuation.fingerprint.value))
                            }
                    }
                }
            )
    }
