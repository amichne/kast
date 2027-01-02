package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ex.ApplicationManagerEx
import io.github.amichne.kast.protocol.contract.HostedEndpointFailure
import java.nio.file.Path
import kotlin.system.exitProcess

/** The existing settlement acknowledgment authorizes this normal, vetoable exit of the selected Host. */
internal fun requestSettledHostExit() {
    val application = ApplicationManager.getApplication()
    application.invokeLater {
        if (ManagedHeadlessHost.current() == null) application.exit()
        else ApplicationManagerEx.getApplicationEx().exit(false, true)
    }
}

/**
 * No client can reach a managed Host without its lifecycle endpoint, not even to stop it, and the live process blocks
 * each later launch. It has opened no project yet, so it ends. The launcher log keeps this line for the user.
 */
internal fun endUnreachableHost(directory: Path, failure: HostedEndpointFailure): Nothing {
    System.err.println("host_endpoint=REJECTED failure=${failure.name} path=$directory")
    exitProcess(UNREACHABLE_HOST_STATUS)
}

private const val UNREACHABLE_HOST_STATUS = 3
