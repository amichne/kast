package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.ToolRpcFailure
import java.io.OutputStream
import sun.misc.Signal

internal fun runPublicCliInvocation(
    prepare: () -> PublicPreparedOutput,
    output: OutputStream,
): PublicShellExit {
    val owner = PublicInvocationOwner()
    val worker = Thread({ runPublicWorker(owner, prepare, output) }, "kast-public-query")
    for ((name, status) in listOf("INT" to PublicShellExit.INTERRUPTED, "TERM" to PublicShellExit.TERMINATED)) {
        // This process entry retains its handlers through exit, including the interval after worker settlement.
        Signal.handle(Signal(name)) { if (owner.cancel(status)) worker.interrupt() }
    }
    worker.start()
    joinPublicWorker(owner, worker)
    return owner.exit
}

private fun runPublicWorker(
    owner: PublicInvocationOwner,
    prepare: () -> PublicPreparedOutput,
    output: OutputStream,
) {
    try {
        if (owner.active) owner.publish(presentPublicOutput(prepare()), output)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        owner.publishDefect({ presentPublicOutput(publicFailure(ToolRpcFailure.INVOCATION_FAILED)) }, output)
    } catch (_: Exception) {
        owner.publishDefect({ presentPublicOutput(publicFailure(ToolRpcFailure.INVOCATION_FAILED)) }, output)
    } finally {
        val _ = owner.failedIfActive()
    }
}

/** A projection that reaches its byte limit is replaced by its jq rejection; every other document is published. */
internal fun presentPublicOutput(prepared: PublicPreparedOutput): PublicPreparedOutput =
    when (prepared.content) {
        PublicOutputContent.HELP,
        PublicOutputContent.ABSENT,
        PublicOutputContent.DOCUMENT -> prepared
        is PublicOutputContent.Projection ->
            if (prepared.text.toByteArray(Charsets.UTF_8).size >= prepared.content.limits.bytes)
                jqPresentationFailure(prepared.content)
            else prepared
    }

private fun joinPublicWorker(owner: PublicInvocationOwner, worker: Thread) {
    var interrupted = false
    var joined = false
    while (!joined) {
        try {
            worker.join()
            joined = true
        } catch (_: InterruptedException) {
            interrupted = true
            if (owner.cancel(PublicShellExit.INTERRUPTED)) worker.interrupt()
        }
    }
    if (interrupted) Thread.currentThread().interrupt()
}
