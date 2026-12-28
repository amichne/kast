package io.github.amichne.kast.relation.contract

/**
 * Why the source of one call fact is a caller of its target. A fact whose occurrence runs in the body of its source is
 * [Lexical]. A callback fact names the declaration that runs the callback that contains the occurrence, and keeps the
 * evidence that proves it. Attribution is part of fact identity: two facts that differ only here are two facts.
 */
sealed interface RelationCallerAttribution {
    /** The source lexically contains the occurrence, and the occurrence runs in its own body. */
    data object Lexical : RelationCallerAttribution

    /** The source runs a callback that contains the occurrence. */
    sealed interface Callback : RelationCallerAttribution {
        /** The weakest class in the evidence of the callback and of each lambda that encloses it. */
        val evidence: CallbackEvidenceClass
    }

    /** The set rule [rule] names the source as the member that later runs the stored callback. */
    data class CallbackInvoker(val rule: DeclaredCallbackEffectRuleIdentity) : Callback {
        override val evidence: CallbackEvidenceClass
            get() = CallbackEvidenceClass.DECLARED_RULE
    }

    /**
     * The source lexically contains a callback that [proof] shows runs before its callee returns. [proof] is the
     * evidence of the callback alone, so [evidence] can be weaker.
     */
    data class CallbackInPlace(val proof: CallbackInPlaceProof, override val evidence: CallbackEvidenceClass) : Callback

    /** The source is the property whose `lazy` delegate runs the callback on first read. */
    data class CallbackDeferred(override val evidence: CallbackEvidenceClass) : Callback
}

/** Who proves that a callback runs before its callee returns. */
sealed interface CallbackInPlaceProof {
    /** An exhaustive compiler scan of the callee body found every invocation of the parameter. */
    data object CompilerScan : CallbackInPlaceProof

    /** The dependency binary declares the parameter in place: a contract, an inline parameter or a reviewed model. */
    data object BinaryContract : CallbackInPlaceProof

    /** The set rule [rule] declares that the callee runs the parameter in place. */
    data class DeclaredEffect(val rule: DeclaredCallbackEffectRuleIdentity) : CallbackInPlaceProof
}

/** The strongest class that a row with this proof can have. */
internal val CallbackInPlaceProof.strongestEvidence: CallbackEvidenceClass
    get() =
        when (this) {
            CallbackInPlaceProof.CompilerScan -> CallbackEvidenceClass.SCANNED_BODY
            CallbackInPlaceProof.BinaryContract -> CallbackEvidenceClass.INLINE_PARAMETER
            is CallbackInPlaceProof.DeclaredEffect -> CallbackEvidenceClass.DECLARED_RULE
        }

/**
 * A caller fact can name each declaration that runs a callback. A callee fact has the supplier as its source, so it can
 * name only a callback that runs in place. Every other relation meaning is [RelationCallerAttribution.Lexical].
 */
internal fun RelationCallerAttribution.admittedBy(request: RelationRequest): Boolean =
    when (this) {
        RelationCallerAttribution.Lexical -> true
        is RelationCallerAttribution.CallbackInPlace -> request.meaning is RelationMeaning.CallEdge
        is RelationCallerAttribution.CallbackInvoker,
        is RelationCallerAttribution.CallbackDeferred -> request.meaning == RelationMeaning.Callers
    }

/** Lexical facts add no fields, so the identity of each fact that existed before callback rows does not change. */
internal fun RelationCallerAttribution.canonicalFields(): List<String> =
    when (this) {
        RelationCallerAttribution.Lexical -> emptyList()
        is RelationCallerAttribution.CallbackInvoker -> listOf("callback-invoker") + rule.canonicalFields()
        is RelationCallerAttribution.CallbackInPlace ->
            listOf("callback-in-place") +
                when (val proof = proof) {
                    CallbackInPlaceProof.CompilerScan -> listOf("compiler-scan")
                    CallbackInPlaceProof.BinaryContract -> listOf("binary-contract")
                    is CallbackInPlaceProof.DeclaredEffect -> listOf("declared-effect") + proof.rule.canonicalFields()
                } +
                evidence.name
        is RelationCallerAttribution.CallbackDeferred -> listOf("callback-deferred", evidence.name)
    }

private fun DeclaredCallbackEffectRuleIdentity.canonicalFields(): List<String> =
    listOf(set.value, version.value.toString(), digest.value, rule.value)
