package support.architecture

/** Each native effect stays within its exact lifecycle owner and entry points. */
internal object HostedWorkspaceRefreshAuthority {
    val owner = JvmClassName("io/github/amichne/kast/runtime/hosted/workspace/IntellijWorkspaceRefreshPort")
    val specOwner = JvmClassName("io/github/amichne/kast/runtime/hosted/workspace/IntellijWorkspaceRefreshPortKt")
    val childrenOwner = JvmClassName("io/github/amichne/kast/runtime/hosted/workspace/WorkspaceRefreshCoveredChildrenKt")
    val libraryOwner = JvmClassName("io/github/amichne/kast/runtime/hosted/workspace/LibraryRefresh")

    /** Loads the recorded directories of library archives into memory, so that a package lookup opens no archive. */
    val libraryNamesOwner = JvmClassName("io/github/amichne/kast/runtime/hosted/workspace/LibraryNames")
    val bundleOwner = JvmClassName("io/github/amichne/kast/runtime/hosted/lifecycle/NativeHostBundleRefreshRoot")
    private val bundleSubmit = JvmMember.of(bundleOwner.internalName, "submit",
        "(Lkotlin/jvm/functions/Function0;)Lio/github/amichne/kast/runtime/hosted/lifecycle/HostRefreshSubmission;")
    private const val BUILDER = "com/intellij/openapi/externalSystem/importing/ImportSpecBuilder"
    private val managedArguments = JvmMember.of(BUILDER, "withArguments", "(Ljava/lang/String;)L$BUILDER;")
    private val quietImport = JvmMember.of(specOwner.internalName, "quietWorkspaceImport",
        "(Lcom/intellij/openapi/project/Project;Ljava/util/concurrent/CompletableFuture;Z" +
            "Lio/github/amichne/kast/runtime/hosted/workspace/ManagedGradleTrustStore;" +
            "Lio/github/amichne/kast/runtime/hosted/workspace/BuildReadObserver;)L$BUILDER;")
    private val privateGradleSettings = JvmMember.of(owner.internalName, "privateGradleSettings",
        "(Lio/github/amichne/kast/runtime/hosted/lifecycle/ManagedHeadlessHost;Ljava/nio/file/Path;)Lio/github/amichne/kast/kernel/Refinement;")
    private val privateGradleTargets = setOf(
        JvmMember.of("org/jetbrains/plugins/gradle/service/project/open/GradleProjectImportUtil", "setupGradleSettings", "(Lorg/jetbrains/plugins/gradle/settings/GradleSettings;)V"),
        JvmMember.of("org/jetbrains/plugins/gradle/settings/GradleProjectSettings", "setGradleJvm", "(Ljava/lang/String;)V"),
    )
    private val importTargets = setOf(
        JvmMember.of(BUILDER, "<type>", ""),
        JvmMember.of(BUILDER, "<init>", "(Lcom/intellij/openapi/project/Project;Lcom/intellij/openapi/externalSystem/model/ProjectSystemId;)V"),
        JvmMember.of(BUILDER, "use", "(Lcom/intellij/openapi/externalSystem/service/execution/ProgressExecutionMode;)L$BUILDER;"),
        JvmMember.of(BUILDER, "withImportProjectData", "(Z)L$BUILDER;"),
        JvmMember.of(BUILDER, "withActivateToolWindowOnStart", "(Z)L$BUILDER;"),
        JvmMember.of(BUILDER, "withActivateToolWindowOnFailure", "(Z)L$BUILDER;"),
        JvmMember.of(BUILDER, "dontNavigateToError", "()L$BUILDER;"),
        JvmMember.of("com/intellij/openapi/externalSystem/util/ExternalSystemUtil", "linkExternalProject", "(Lcom/intellij/openapi/externalSystem/settings/ExternalProjectSettings;L$BUILDER;)V"),
        JvmMember.of("org/jetbrains/plugins/gradle/service/project/open/GradleProjectImportUtil", "createLinkSettings", "(Ljava/nio/file/Path;Lcom/intellij/openapi/project/Project;)Lorg/jetbrains/plugins/gradle/settings/GradleProjectSettings;"),
        JvmMember.of(BUILDER, "withCallback", "(Ljava/util/concurrent/CompletableFuture;)L$BUILDER;"),
        JvmMember.of("com/intellij/openapi/externalSystem/util/ExternalSystemUtil", "refreshProject", "(Ljava/lang/String;L$BUILDER;)V"),
    )
    private val dirtyTree = JvmMember.of("com/intellij/openapi/vfs/VfsUtil", "markDirty",
        "(ZZ[Lcom/intellij/openapi/vfs/VirtualFile;)Ljava/util/List;")
    private val fileTargets = setOf(JvmMember.of("com/intellij/openapi/vfs/newvfs/RefreshQueue", "refresh",
        "(ZZLjava/lang/Runnable;[Lcom/intellij/openapi/vfs/VirtualFile;)V"), dirtyTree,
    )
    private val loadCoveredChildren = JvmMember.of(childrenOwner.internalName, "loadCoveredChildren",
        "(Lio/github/amichne/kast/runtime/hosted/workspace/RefreshSessionRoots;)Lio/github/amichne/kast/runtime/hosted/workspace/CoveredChildrenLoad;")
    private val childrenTargets = setOf(
        JvmMember.of("com/intellij/openapi/vfs/VirtualFile", "getChildren", "()[Lcom/intellij/openapi/vfs/VirtualFile;"),
        JvmMember.of("com/intellij/openapi/vfs/VfsUtilCore", "visitChildrenRecursively",
            "(Lcom/intellij/openapi/vfs/VirtualFile;Lcom/intellij/openapi/vfs/VirtualFileVisitor;)Lcom/intellij/openapi/vfs/VirtualFileVisitor\$Result;"),
    )
    private const val FILE = "com/intellij/openapi/vfs/VirtualFile"
    private val compareLibraries = JvmMember.of(libraryOwner.internalName, "compareWithDisk", "(Ljava/util/List;)V")
    private val compareTargets = setOf(
        dirtyTree,
        JvmMember.of("com/intellij/openapi/vfs/newvfs/RefreshQueue", "refresh",
            "(ZZLjava/lang/Runnable;Ljava/util/Collection;)V"),
    )
    private val refreshLibraries = JvmMember.of(libraryOwner.internalName, "refresh",
        "(Lio/github/amichne/kast/runtime/hosted/workspace/LibraryFiles;)V")
    private val findLibrary = JvmMember.of("com/intellij/openapi/vfs/LocalFileSystem", "refreshAndFindFileByPath",
        "(Ljava/lang/String;)L$FILE;")
    private val knownEntries = JvmMember.of(libraryOwner.internalName, "knownEntries", "(L$FILE;)Ljava/util/List;")
    private val loadLibraryNames = JvmMember.of(libraryNamesOwner.internalName, "loadRecorded", "(L$FILE;)V")
    private val visitEntries = JvmMember.of("com/intellij/openapi/vfs/VfsUtilCore", "visitChildrenRecursively",
        "(L$FILE;Lcom/intellij/openapi/vfs/VirtualFileVisitor;)Lcom/intellij/openapi/vfs/VirtualFileVisitor\$Result;")
    val effectSetFilesOwner = JvmClassName("io/github/amichne/kast/runtime/hosted/effects/HostedDeclaredEffectSetFiles")
    private val effectSetExpand = JvmMember.of(effectSetFilesOwner.internalName, "expand",
        "(Lio/github/amichne/kast/protocol/contract/DeclaredEffectSetGlob;)Lio/github/amichne/kast/protocol/contract/CallbackEffectGlobExpansion;")
    private val effectSetWalk = JvmMember.of("java/nio/file/Files", "walk",
        "(Ljava/nio/file/Path;I[Ljava/nio/file/FileVisitOption;)Ljava/util/stream/Stream;")

    /** Finds and hashes the build scripts and the source of build logic, whose change makes a saved model stale. */
    val buildLogicOwner = JvmClassName("io/github/amichne/kast/runtime/hosted/workspace/BuildLogicWalk")

    /** Finds and hashes what a build script can read, so that the model of an archive fits only the same files. */
    val checkoutOwner = JvmClassName("io/github/amichne/kast/runtime/hosted/workspace/CheckoutWalk")

    /** Writes the init script of one import into the Host's private system directory, and reads its results there. */
    val buildReadOwner = JvmClassName("io/github/amichne/kast/runtime/hosted/workspace/BuildReadDirectory")

    /**
     * Copies the klibs that an import extracted below `.kotlin/metadata` of the checkout into the Host's private
     * storage, and writes those of a trusted model back, each only when it is absent.
     */
    val transformedLibraryOwner =
        JvmClassName("io/github/amichne/kast/runtime/hosted/lifecycle/TransformedLibraryFiles")

    private val modelInputOwners = setOf(buildLogicOwner, checkoutOwner)
    private val modelInputWalk = JvmMember.of("java/nio/file/Files", "walkFileTree",
        "(Ljava/nio/file/Path;Ljava/util/Set;ILjava/nio/file/FileVisitor;)Ljava/nio/file/Path;")
    private val bundleTargets = setOf(dirtyTree,
        JvmMember.of("com/intellij/openapi/vfs/LocalFileSystem", "refreshFiles",
            "(Ljava/lang/Iterable;ZZLjava/lang/Runnable;)V"),
    )

    /** Scoped caller grants do not authorize other entry points. */
    fun retainsBoundary(effect: EffectObservation): Boolean {
        return when (effect.effect) {
            ForbiddenEffect.GRADLE_IMPORT ->
                effect.module == ModuleId.RUNTIME_HOSTED &&
                    ((effect.caller.owner in setOf(owner, specOwner) && effect.target in importTargets) ||
                        (effect.caller == privateGradleSettings && effect.target in privateGradleTargets) ||
                        (effect.caller == quietImport && effect.target == managedArguments))
            ForbiddenEffect.RECURSIVE_VFS_REFRESH ->
                effect.module == ModuleId.RUNTIME_HOSTED &&
                    when {
                        effect.caller.owner == owner -> effect.target in fileTargets
                        effect.caller == bundleSubmit -> effect.target in bundleTargets
                        effect.caller == compareLibraries -> effect.target in compareTargets
                        effect.caller == refreshLibraries -> effect.target == findLibrary
                        else -> false
                    }
            // Loads persisted VFS children of the imported refresh scope so the refresh lists those directories again.
            // Or walks one declared effect set glob's literal base, depth-bounded, never the whole repository.
            // Or finds the source of build logic, the build scripts and the other files that a script can read.
            ForbiddenEffect.REPOSITORY_TRAVERSAL ->
                when (effect.caller.owner) {
                    UnreadSourceFilesAuthority.owner -> UnreadSourceFilesAuthority.retainsTraversal(effect)
                    UnreadableLibrariesAuthority.owner -> UnreadableLibrariesAuthority.retainsTraversal(effect)
                    else ->
                        effect.module == ModuleId.RUNTIME_HOSTED &&
                            ((effect.caller == loadCoveredChildren && effect.target in childrenTargets) ||
                                (effect.caller in setOf(knownEntries, loadLibraryNames) &&
                                    effect.target == visitEntries) ||
                                (effect.caller == effectSetExpand && effect.target == effectSetWalk) ||
                                (effect.caller.owner in modelInputOwners && effect.target == modelInputWalk))
                }
            ForbiddenEffect.PHYSICAL_SOURCE_READ ->
                effect.caller.owner != UnreadableLibrariesAuthority.owner ||
                    UnreadableLibrariesAuthority.retainsRead(effect)
            ForbiddenEffect.SYSTEM_CLOCK,
            ForbiddenEffect.PROCESS_ENVIRONMENT,
            ForbiddenEffect.DEFAULT_FILESYSTEM,
            ForbiddenEffect.RANDOM_SOURCE,
            ForbiddenEffect.INTELLIJ_PLATFORM,
            ForbiddenEffect.NATIVE_RELATION_SEARCH,
            ForbiddenEffect.PROJECT_FILE_INDEX_AUTHORITY,
            ForbiddenEffect.PROJECT_READ_EPOCH_AUTHORITY,
            ForbiddenEffect.UDS_BIND,
            ForbiddenEffect.ENDPOINT_DESCRIPTOR_WRITE,
            ForbiddenEffect.PROJECT_OPEN,
            ForbiddenEffect.INTELLIJ_WRITE,
            ForbiddenEffect.FILESYSTEM_WRITE,
            ForbiddenEffect.SOURCE_FILESYSTEM_WRITE,
            ForbiddenEffect.JDBC,
            ForbiddenEffect.GRADLE_PLATFORM,
            ForbiddenEffect.INDEXING_CYCLE,
            ForbiddenEffect.SOURCE_CONTENT_HASH,
            ForbiddenEffect.NETWORK_ACCESS,
            ForbiddenEffect.BLOCKING_WAIT,
            ForbiddenEffect.WORKSPACE_TRANSITION,
            ForbiddenEffect.GRAPH_BUILD,
            ForbiddenEffect.PROCESS_CONTROL,
            ForbiddenEffect.ANALYSIS_BACKEND,
            ForbiddenEffect.MUTATION_AUTHORITY,
            ForbiddenEffect.ISOLATED_RUNTIME,
            ForbiddenEffect.INSTALLATION_PATH_DERIVATION,
            ForbiddenEffect.INSTALLATION_PARENT_DERIVATION -> true
        }
    }
}
