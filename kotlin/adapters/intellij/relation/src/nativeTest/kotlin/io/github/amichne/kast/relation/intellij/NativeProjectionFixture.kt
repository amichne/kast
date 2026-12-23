package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.project.Project
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.WorkAllowance
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation

/** The projection of a Host with no configured read limits. Production callers must pass the configured limits. */
internal fun defaultLimitProjection(
    project: Project,
    workspaceRoot: CanonicalWorkspaceRoot,
    observation: IntellijReadObservation = IntellijReadObservation.None,
    workAllowance: WorkAllowance = defaultRelationCompilerTypeAllowance(),
): IntellijK2RelationProjection =
    IntellijK2RelationProjection(
        project = project,
        workspaceRoot = workspaceRoot,
        limits = ReadLimits.Default,
        observation = observation,
        workAllowance = workAllowance,
    )
