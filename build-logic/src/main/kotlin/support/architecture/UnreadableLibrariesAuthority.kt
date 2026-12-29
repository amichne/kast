package support.architecture

/**
 * A library that the IDE cannot read has no index entry that says so. One owner looks at the content of a class root
 * and at the version in its Kotlin module file, so that an answer that such a library can change is not called
 * complete. It reads no source.
 */
internal object UnreadableLibrariesAuthority {
    val owner = JvmClassName("io/github/amichne/kast/workspace/intellij/read/UnreadableLibraries")
    private const val FILE = "com/intellij/openapi/vfs/VirtualFile"
    private val children = JvmMember.of(FILE, "getChildren", "()[L$FILE;")
    private val content = JvmMember.of(FILE, "getInputStream", "()Ljava/io/InputStream;")

    fun retainsTraversal(effect: EffectObservation): Boolean =
        effect.module == ModuleId.WORKSPACE_INTELLIJ_READ &&
            effect.caller.name.value in setOf("isReadable", "kotlinModules") &&
            effect.target == children

    fun retainsRead(effect: EffectObservation): Boolean =
        effect.module == ModuleId.WORKSPACE_INTELLIJ_READ &&
            effect.caller.name.value == "hasKnownVersion" &&
            effect.target == content
}
