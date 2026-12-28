package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.components.Service
import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** What reads know of the component calls in one file. */
internal sealed interface FileComponentCalls {
    /** Every component call of the file, which can be none. */
    data class Found(val calls: List<ComponentCall>) : FileComponentCalls

    /** The platform gives no syntax tree or no identity for the file, so no read can account for its calls. */
    data object Unreadable : FileComponentCalls
}

/** The component calls that earlier reads found. */
internal sealed interface ComponentCallReuse {
    /** The calls of [file] from an earlier read, or from [read] if no earlier read found them. */
    fun calls(file: SymbolDiscoveryFileIdentity, read: () -> FileComponentCalls): FileComponentCalls

    data object Disabled : ComponentCallReuse {
        override fun calls(file: SymbolDiscoveryFileIdentity, read: () -> FileComponentCalls) = read()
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

    private class UnderAuthority(val authority: SemanticReadAuthority, val capacity: Long) : ComponentCallReuse {
        private val files = ConcurrentHashMap<SymbolDiscoveryFileIdentity, FileComponentCalls.Found>()
        private val retainedBytes = AtomicLong()

        override fun calls(file: SymbolDiscoveryFileIdentity, read: () -> FileComponentCalls): FileComponentCalls =
            files[file]
                ?: read().also { found ->
                    when (found) {
                        is FileComponentCalls.Found -> retain(file, found)
                        FileComponentCalls.Unreadable -> Unit
                    }
                }

        /** Beyond the capacity, each later read finds the calls again. */
        private fun retain(file: SymbolDiscoveryFileIdentity, found: FileComponentCalls.Found) {
            val bytes = FILE_BYTES + found.calls.size * CALL_BYTES
            if (retainedBytes.addAndGet(bytes) > capacity || files.putIfAbsent(file, found) != null) {
                val _ = retainedBytes.addAndGet(-bytes)
            }
        }
    }
}

/** Upper estimates of one map entry with its path, and of one call with its target. */
private const val FILE_BYTES = 384L
private const val CALL_BYTES = 512L
