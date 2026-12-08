package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.progress.ProcessCanceledException
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshFailure as PublicFailure

/** How a refresh that cannot start, or that throws while starting, reports its effect result. */
internal fun PublicFailure.startResult(): WorkspaceRefreshEffectResult =
    when (this) {
        PublicFailure.UNSAVED_DOCUMENTS -> WorkspaceRefreshEffectResult.UNSAVED_DOCUMENTS
        PublicFailure.UNLINKED_BUILD -> WorkspaceRefreshEffectResult.UNLINKED_BUILD
        PublicFailure.MODEL_RELOAD_REQUIRED,
        PublicFailure.NEWER_CHANGE -> WorkspaceRefreshEffectResult.BUSY
        PublicFailure.DISPOSED -> WorkspaceRefreshEffectResult.DISPOSED
        else -> WorkspaceRefreshEffectResult.FAILED
    }

internal fun startFailure(exception: RuntimeException): WorkspaceRefreshEffectResult =
    if (exception is ProcessCanceledException) WorkspaceRefreshEffectResult.CANCELLED
    else WorkspaceRefreshEffectResult.FAILED
