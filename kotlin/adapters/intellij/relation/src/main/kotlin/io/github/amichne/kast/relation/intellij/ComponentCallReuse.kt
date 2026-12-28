package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.components.Service
import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import java.util.concurrent.ConcurrentHashMap

/** What reads know of the component calls in one file. */
internal sealed interface FileComponentCalls {
    /** Every component call of the file, which can be none. */
    data class Found(val calls: List<ComponentCall>) : FileComponentCalls

    /** The platform gives no syntax tree or no identity for the file, so no read can account for its calls. */
    data object Unreadable : FileComponentCalls
}

/** The component calls that reads of one authority find for each other. */
internal sealed interface ComponentCallReuse {
    /**
     * Gives [visit] the calls of each of [files] in order, until it answers false. [read] finds the calls of a file
     * that no read has found.
     */
    fun visit(
        files: List<SymbolDiscoveryFileIdentity>,
        read: (SymbolDiscoveryFileIdentity) -> FileComponentCalls,
        visit: (SymbolDiscoveryFileIdentity, FileComponentCalls) -> Boolean,
    ): Boolean

    data object Disabled : ComponentCallReuse {
        override fun visit(
            files: List<SymbolDiscoveryFileIdentity>,
            read: (SymbolDiscoveryFileIdentity) -> FileComponentCalls,
            visit: (SymbolDiscoveryFileIdentity, FileComponentCalls) -> Boolean,
        ): Boolean = files.all { visit(it, read(it)) }
    }
}

/**
 * The component calls of one project, for reads of different subjects and requests.
 *
 * An edit of any file can change the target of a call in another file, so the calls hold for one read authority only.
 * The first read under another authority drops them. A read that starts under an authority that has moved can still add
 * calls, but its own validation rejects it and no later read has that authority. Only detached values are kept.
 */
@Service(Service.Level.PROJECT)
class RetainedComponentCalls {
    private var current: UnderAuthority? = null

    @Synchronized
    internal fun under(authority: SemanticReadAuthority, limits: ReadLimits): ComponentCallReuse {
        val capacity = limits[ReadLimitParameter.QUERY_CHECKPOINT_BYTES].value.toLong()
        val retained = current
        return if (retained != null && retained.authority == authority && retained.capacity == capacity) retained
        else UnderAuthority(authority, capacity).also { current = it }
    }

    /**
     * Reads that overlap divide the files. A read that comes to a file while another read has it does not wait and does
     * not repeat the work: it reads the next file that no read has, and then looks again. No read depends on the
     * progress of another one, because it reads the file itself when it has no other file left.
     */
    private class UnderAuthority(val authority: SemanticReadAuthority, val capacity: Long) : ComponentCallReuse {
        private val retained = ConcurrentHashMap<SymbolDiscoveryFileIdentity, FileComponentCalls.Found>()
        private val reading: MutableSet<SymbolDiscoveryFileIdentity> = ConcurrentHashMap.newKeySet()
        private var retainedBytes = 0L
        @Volatile private var full = false

        override fun visit(
            files: List<SymbolDiscoveryFileIdentity>,
            read: (SymbolDiscoveryFileIdentity) -> FileComponentCalls,
            visit: (SymbolDiscoveryFileIdentity, FileComponentCalls) -> Boolean,
        ): Boolean {
            val ahead = files.iterator()
            return files.all { file -> visit(file, calls(file, ahead, read)) }
        }

        private tailrec fun calls(
            file: SymbolDiscoveryFileIdentity,
            ahead: Iterator<SymbolDiscoveryFileIdentity>,
            read: (SymbolDiscoveryFileIdentity) -> FileComponentCalls,
        ): FileComponentCalls =
            when (val claim = claim(file, read)) {
                is Claim.Known -> claim.calls
                Claim.Busy -> if (readAhead(ahead, read)) calls(file, ahead, read) else read(file)
            }

        /** Reads the next file that no read has. When the calls of a file did not fit, work ahead would be lost. */
        private fun readAhead(
            ahead: Iterator<SymbolDiscoveryFileIdentity>,
            read: (SymbolDiscoveryFileIdentity) -> FileComponentCalls,
        ): Boolean {
            val next = ahead.asSequence().takeWhile { !full }.find { !retained.containsKey(it) && it !in reading }
            return next != null &&
                when (claim(next, read)) {
                    Claim.Busy,
                    is Claim.Known -> true
                }
        }

        /** The known calls of [file], or the calls that [read] finds now, unless another read has the file. */
        private fun claim(
            file: SymbolDiscoveryFileIdentity,
            read: (SymbolDiscoveryFileIdentity) -> FileComponentCalls,
        ): Claim =
            when (val known = retained[file]) {
                null -> if (reading.add(file)) Claim.Known(readClaimed(file, read)) else Claim.Busy
                else -> Claim.Known(known)
            }

        /** A cancelled read, and calls that do not fit, leave the file to the next read. */
        private fun readClaimed(
            file: SymbolDiscoveryFileIdentity,
            read: (SymbolDiscoveryFileIdentity) -> FileComponentCalls,
        ): FileComponentCalls =
            try {
                // Another read can have kept the calls just before this one claimed the file.
                retained[file] ?: read(file).also { retain(file, it) }
            } finally {
                reading -= file
            }

        @Synchronized
        private fun retain(file: SymbolDiscoveryFileIdentity, found: FileComponentCalls) =
            when (found) {
                FileComponentCalls.Unreadable -> Unit
                is FileComponentCalls.Found -> {
                    val total = retainedBytes + FILE_BYTES + found.calls.size * CALL_BYTES
                    if (total <= capacity) {
                        retained[file] = found
                        retainedBytes = total
                    } else full = true
                }
            }
    }

    private sealed interface Claim {
        data object Busy : Claim

        data class Known(val calls: FileComponentCalls) : Claim
    }
}

/** Upper estimates of one map entry with its path, and of one call with its target. */
private const val FILE_BYTES = 384L
private const val CALL_BYTES = 512L
