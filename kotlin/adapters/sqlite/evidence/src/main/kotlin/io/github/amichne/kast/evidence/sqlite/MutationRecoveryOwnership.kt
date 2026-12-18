package io.github.amichne.kast.evidence.sqlite

/** When the holder's process started, as far as the operating system reports it. */
internal sealed interface ProcessStart {
    data class Known(val epochMillis: Long) : ProcessStart

    data object Unknown : ProcessStart
}

/** The process that holds a rollback reservation. Only its holder may restore the source or resolve it. */
internal data class MutationRecoveryOwner(val pid: Long, val start: ProcessStart) {
    /** Egress: the stored spelling, at most 41 characters. */
    val spelling: String
        get() =
            "pid:$pid:" +
                when (start) {
                    is ProcessStart.Known -> start.epochMillis.toString()
                    ProcessStart.Unknown -> UNKNOWN_START
                }

    companion object {
        private const val UNKNOWN_START = "unknown"
        private val SPELLING = Regex("pid:([0-9]{1,18}):([0-9]{1,18}|$UNKNOWN_START)")

        /** Ingress: a stored spelling that this adapter did not write is malformed. */
        fun parse(raw: String): StoredReservationHolder =
            when (val match = SPELLING.matchEntire(raw)) {
                null -> StoredReservationHolder.Malformed
                else -> {
                    val (pid, start) = match.destructured
                    val parsedStart =
                        if (start == UNKNOWN_START) ProcessStart.Unknown else ProcessStart.Known(start.toLong())
                    StoredReservationHolder.Held(MutationRecoveryOwner(pid.toLong(), parsedStart))
                }
            }
    }
}

internal sealed interface StoredReservationHolder {
    data class Held(val owner: MutationRecoveryOwner) : StoredReservationHolder

    data object Malformed : StoredReservationHolder
}

/** How a stored holder stands against the process that wants to act on its reservation. */
internal enum class ReservationStanding {
    /** This process holds the reservation. */
    CURRENT,

    /** Another holder may still act, so the reservation stays with it. */
    LIVE,

    /** The holder is proven gone, so its reservation can be taken over. */
    GONE,
}

/** Names this process as a holder and decides whether an earlier holder may still act. */
internal interface MutationRecoveryOwnership {
    val current: MutationRecoveryOwner

    fun standing(holder: MutationRecoveryOwner): ReservationStanding

    /**
     * The operating-system process. A holder is gone only when its pid names no process, or names one that started at
     * another known time. An unknown start is live, so a takeover never races a process that may still restore source.
     */
    data object Process : MutationRecoveryOwnership {
        override val current: MutationRecoveryOwner = ProcessHandle.current().owner()

        override fun standing(holder: MutationRecoveryOwner): ReservationStanding =
            if (holder == current) ReservationStanding.CURRENT
            else
                ProcessHandle.of(holder.pid).map { standing(holder.start, it.start()) }.orElse(ReservationStanding.GONE)

        private fun standing(held: ProcessStart, running: ProcessStart): ReservationStanding =
            when (held) {
                ProcessStart.Unknown -> ReservationStanding.LIVE
                is ProcessStart.Known ->
                    when (running) {
                        ProcessStart.Unknown -> ReservationStanding.LIVE
                        is ProcessStart.Known ->
                            if (running == held) ReservationStanding.LIVE else ReservationStanding.GONE
                    }
            }

        private fun ProcessHandle.owner(): MutationRecoveryOwner = MutationRecoveryOwner(pid(), start())

        private fun ProcessHandle.start(): ProcessStart =
            info()
                .startInstant()
                .map<ProcessStart> { ProcessStart.Known(it.toEpochMilli()) }
                .orElse(ProcessStart.Unknown)
    }
}
