package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.appserver.DaemonOperationCall
import io.github.amichne.kast.appserver.query.PublicToolCanonical
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** How one use of a workspace binding shares it with the others. */
internal enum class WorkspaceUse {
    /** A semantic read. Reads overlap; the Host bounds its own readers and queues the rest. */
    READ,

    /** A source change, or closing the binding. It runs alone. */
    EXCLUSIVE,
}

internal fun DaemonOperationCall.workspaceUse(): WorkspaceUse =
    when (this) {
        is DaemonOperationCall.Change -> WorkspaceUse.EXCLUSIVE
        is DaemonOperationCall.Canonical,
        DaemonOperationCall.WorkspaceStatus,
        DaemonOperationCall.PrepareWorkspace -> WorkspaceUse.READ
        is DaemonOperationCall.PublicTool ->
            when (tool.canonical) {
                is PublicToolCanonical.Change -> WorkspaceUse.EXCLUSIVE
                is PublicToolCanonical.Query,
                is PublicToolCanonical.Source,
                is PublicToolCanonical.Diagnostics -> WorkspaceUse.READ
            }
    }

/**
 * Reads share the binding; an exclusive use waits for every read to finish and holds back later ones. Waiters are
 * served first come, first served, so a waiting exclusive use is never overtaken by a read that arrives after it.
 */
internal class WorkspacePermit {
    private val slots = Semaphore(READ_CAPACITY)
    private val exclusive = Mutex()

    suspend fun <T> use(kind: WorkspaceUse, action: suspend () -> T): T =
        when (kind) {
            WorkspaceUse.READ -> read(action)
            WorkspaceUse.EXCLUSIVE -> alone(action)
        }

    private suspend fun <T> read(action: suspend () -> T): T {
        slots.acquire()
        try {
            return action()
        } finally {
            slots.release()
        }
    }

    private suspend fun <T> alone(action: suspend () -> T): T =
        exclusive.withLock {
            var held = 0
            try {
                while (held < READ_CAPACITY) {
                    slots.acquire()
                    held++
                }
                action()
            } finally {
                withContext(NonCancellable) { repeat(held) { slots.release() } }
            }
        }

    private companion object {
        /** The Host admits 16 connections by default; more reads here would only wait there. */
        const val READ_CAPACITY = 16
    }
}
