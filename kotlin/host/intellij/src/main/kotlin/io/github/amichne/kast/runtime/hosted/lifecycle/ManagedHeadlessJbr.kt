package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ProjectRootManager
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Register the managed JBR in the private profile before any project opens. A rebuilt generation starts without the
 * profile's SDK table, and a reused project names its SDK; registering first keeps that name bound to this JBR.
 */
internal fun ManagedHeadlessHost.registerManagedJbr(): Refinement<Sdk, WorkspaceRefreshFailure> {
    val java = JavaSdk.getInstance()
    val home = environment.gradleJavaHome.toString()
    if (!java.isValidSdkHome(home)) {
        recordManagedHeadless(ManagedHeadlessObservation.JbrRejected(HeadlessJbrFailure.INVALID_HOME))
        return Refinement.Rejected(WorkspaceRefreshFailure.EFFECT_FAILED)
    }
    val table = ProjectJdkTable.getInstance()
    val existing = table.allJdks.filter { it.homePath == home && it.sdkType == java }
    if (existing.size > 1) {
        recordManagedHeadless(ManagedHeadlessObservation.JbrRejected(HeadlessJbrFailure.AMBIGUOUS_REGISTRATION))
        return Refinement.Rejected(WorkspaceRefreshFailure.EFFECT_FAILED)
    }
    val sdk = existing.singleOrNull() ?: java.createJdk("Kast JBR: $home", home, false)
    if (existing.isEmpty()) WriteAction.run<RuntimeException> { table.addJdk(sdk) }
    return Refinement.Refined(sdk)
}

/** The private profile needs its own SDK before native Gradle JVM selection can run without a dialog. */
internal fun ManagedHeadlessHost.prepareProjectJbr(project: Project): Refinement<Unit, WorkspaceRefreshFailure> {
    val sdk =
        when (val registered = registerManagedJbr()) {
            is Refinement.Rejected -> return registered
            is Refinement.Refined -> registered.value
        }
    val roots = ProjectRootManager.getInstance(project)
    if (roots.projectSdk != sdk) WriteAction.run<RuntimeException> { roots.projectSdk = sdk }
    recordManagedHeadless(ManagedHeadlessObservation.JbrConfigured)
    return Refinement.Refined(Unit)
}

/** Every managed open analyzes against the managed JBR, also when the saved SDK name no longer resolves. */
internal suspend fun managedProjectJbr(project: Project): Refinement<Project, IdeLifecycleFailure> {
    val host = ManagedHeadlessHost.current() ?: return Refinement.Refined(project)
    return when (val prepared = withContext(Dispatchers.EDT) { host.prepareProjectJbr(project) }) {
        is Refinement.Rejected -> Refinement.Rejected(prepared.failure.lifecycleFailure())
        is Refinement.Refined -> Refinement.Refined(project)
    }
}
