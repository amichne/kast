package io.github.amichne.kast.change.contract

@JvmInline
value class ChangePlanIdentity private constructor(val value: String) {
    companion object {
        fun parse(value: String): ChangePlanIdentity? =
            value.takeIf { PLAN_IDENTITY.matches(it) }?.let(::ChangePlanIdentity)
    }
}

private val PLAN_IDENTITY = Regex("plan:[0-9a-f]{64}")
