package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * Whether a session hook may prepare a workspace before any query. Only an earlier explicit query grants build trust; a
 * linked Git worktree inherits it from its checkout, as a branch switch in that checkout would.
 */
enum class SessionPreparationTrust {
    /** An earlier query created this root's workspace. */
    TRUSTED_WORKSPACE,
    /** This root is in a linked worktree whose checkout has a workspace at the same relative root. */
    TRUSTED_WORKTREE,
    /** No earlier query trusted this root or its checkout. The hook stays passive. */
    UNTRUSTED,
}

/** Reads recorded workspaces only. It writes nothing and fails closed to [SessionPreparationTrust.UNTRUSTED]. */
fun sessionPreparationTrust(installation: Path, root: Path): SessionPreparationTrust =
    when (val store = containerStore(InstallationLayout.of(installation).share.workspaceStore)) {
        is Refinement.Rejected -> SessionPreparationTrust.UNTRUSTED
        is Refinement.Refined -> sessionPreparationTrust(store.value, root)
    }

internal fun sessionPreparationTrust(store: ContainerStore, root: Path): SessionPreparationTrust {
    if (store.workspace(root) is Refinement.Refined) return SessionPreparationTrust.TRUSTED_WORKSPACE
    val checkout = linkedWorktreeCheckoutRoot(root) ?: return SessionPreparationTrust.UNTRUSTED
    return if (store.workspace(checkout) is Refinement.Refined) SessionPreparationTrust.TRUSTED_WORKTREE
    else SessionPreparationTrust.UNTRUSTED
}

/**
 * The matching root in the main checkout of the linked worktree that holds [root], or null. Git records the link in
 * both directions: the worktree's `.git` file names its administrative directory, and that directory's `gitdir` names
 * the worktree back. A directory can write only its own half, so both must agree.
 */
internal fun linkedWorktreeCheckoutRoot(root: Path): Path? =
    try {
        val top = generateSequence(root) { it.parent }.firstOrNull { Files.exists(it.resolve(".git"), NOFOLLOW_LINKS) }
        top?.let { checkoutRoot(root, it) }
    } catch (_: IOException) {
        null
    } catch (_: InvalidPathException) {
        null
    }

private fun checkoutRoot(root: Path, top: Path): Path? {
    val marker = top.resolve(".git")
    // A `.git` directory is a main checkout or a plain repository, which only its own workspace record can trust.
    if (!Files.isRegularFile(marker, NOFOLLOW_LINKS)) return null
    val pointer = gitPointer(marker, "gitdir: ") ?: return null
    val administration = top.resolve(pointer).toRealPath()
    val common = administration.resolve(gitPointer(administration.resolve("commondir"), "") ?: return null).toRealPath()
    if (common.fileName?.toString() != ".git" || administration.parent != common.resolve("worktrees")) return null
    val back = gitPointer(administration.resolve("gitdir"), "") ?: return null
    if (administration.resolve(back).toRealPath() != marker.toRealPath()) return null
    val candidate = common.parent.resolve(top.relativize(root).toString())
    return if (Files.isDirectory(candidate)) candidate.toRealPath() else null
}

/** The single path a small Git pointer file holds after [prefix]. */
internal fun gitPointer(file: Path, prefix: String): String? {
    if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > MAXIMUM_POINTER_BYTES) return null
    val line = Files.readString(file).trim()
    if (!line.startsWith(prefix) || '\n' in line) return null
    return line.removePrefix(prefix).takeIf(String::isNotEmpty)
}

private const val MAXIMUM_POINTER_BYTES = 4096L
