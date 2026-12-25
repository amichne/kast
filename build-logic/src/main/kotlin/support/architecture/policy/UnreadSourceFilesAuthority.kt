package support.architecture

/**
 * Source that no Gradle import holds has no index and no PSI. One owner lists those files and reads their text, so that
 * an answer that they can change is not called complete.
 */
internal object UnreadSourceFilesAuthority {
    val owner = JvmClassName("io/github/amichne/kast/workspace/intellij/read/UnreadSourceFiles")
    private val sourceSets = JvmMember.of("java/nio/file/Files", "newDirectoryStream",
        "(Ljava/nio/file/Path;Ljava/nio/file/DirectoryStream\$Filter;)Ljava/nio/file/DirectoryStream;")
    private val sourceRoot = JvmMember.of("java/nio/file/Files", "walkFileTree",
        "(Ljava/nio/file/Path;Ljava/util/Set;ILjava/nio/file/FileVisitor;)Ljava/nio/file/Path;")

    fun retainsTraversal(effect: EffectObservation): Boolean =
        effect.module == ModuleId.WORKSPACE_INTELLIJ_READ &&
            ((effect.caller.name.value == "sourceSetDirectories" && effect.target == sourceSets) ||
                (effect.caller.name.value == "below" && effect.target == sourceRoot))
}
