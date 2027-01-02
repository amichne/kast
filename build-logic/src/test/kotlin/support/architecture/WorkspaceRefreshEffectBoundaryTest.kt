package support.architecture

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class WorkspaceRefreshEffectBoundaryTest {
    private val refreshOwner = "io/github/amichne/kast/runtime/hosted/workspace/IntellijWorkspaceRefreshPort"
    private val refresh = JvmMember.of("com/intellij/openapi/externalSystem/util/ExternalSystemUtil", "refreshProject",
        "(Ljava/lang/String;Lcom/intellij/openapi/externalSystem/importing/ImportSpecBuilder;)V")
    private val files = JvmMember.of("com/intellij/openapi/vfs/newvfs/RefreshQueue", "refresh",
        "(ZZLjava/lang/Runnable;[Lcom/intellij/openapi/vfs/VirtualFile;)V")

    private val dirty = JvmMember.of("com/intellij/openapi/vfs/VfsUtil", "markDirty",
        "(ZZ[Lcom/intellij/openapi/vfs/VirtualFile;)Ljava/util/List;")
    private val bundleSubmit = JvmMember.of("io/github/amichne/kast/runtime/hosted/lifecycle/NativeHostBundleRefreshRoot", "submit",
        "(Lkotlin/jvm/functions/Function0;)Lio/github/amichne/kast/runtime/hosted/lifecycle/HostRefreshSubmission;")
    private val bundleFiles = JvmMember.of("com/intellij/openapi/vfs/LocalFileSystem", "refreshFiles",
        "(Ljava/lang/Iterable;ZZLjava/lang/Runnable;)V")

    private val loadChildren = JvmMember.of("io/github/amichne/kast/runtime/hosted/workspace/WorkspaceRefreshCoveredChildrenKt", "loadCoveredChildren",
        "(Lio/github/amichne/kast/runtime/hosted/workspace/RefreshSessionRoots;)Lio/github/amichne/kast/runtime/hosted/workspace/CoveredChildrenLoad;")
    private val children = JvmMember.of("com/intellij/openapi/vfs/VirtualFile", "getChildren", "()[Lcom/intellij/openapi/vfs/VirtualFile;")
    private val visitChildren = JvmMember.of("com/intellij/openapi/vfs/VfsUtilCore", "visitChildrenRecursively",
        "(Lcom/intellij/openapi/vfs/VirtualFile;Lcom/intellij/openapi/vfs/VirtualFileVisitor;)Lcom/intellij/openapi/vfs/VirtualFileVisitor\$Result;")

    @Test
    fun `refresh child loading admits only the exact method and the two VFS child reads`() {
        for (target in listOf(children, visitChildren)) {
            assertInstanceOf<ArchitectureAdmission.Accepted>(admitTraversal(ModuleId.RUNTIME_HOSTED, loadChildren, target))
            assertInstanceOf<ArchitectureAdmission.Rejected>(admitTraversal(ModuleId.RUNTIME_HOSTED, loadChildren.copy(name = JvmMemberName("other")), target))
            assertInstanceOf<ArchitectureAdmission.Rejected>(admitTraversal(ModuleId.RUNTIME_HOSTED, loadChildren.copy(descriptor = JvmDescriptor("()V")), target))
            assertInstanceOf<ArchitectureAdmission.Rejected>(admitTraversal(ModuleId.RUNTIME_HOSTED,
                JvmMember.of("io/github/amichne/kast/runtime/hosted/HostedSemanticServices", "loadCoveredChildren", loadChildren.descriptor.value), target))
            assertInstanceOf<ArchitectureAdmission.Rejected>(admitTraversal(ModuleId.RUNTIME_HOSTED,
                JvmMember.of(refreshOwner, "loadCoveredChildren", loadChildren.descriptor.value), target))
            assertInstanceOf<ArchitectureAdmission.Rejected>(admitTraversal(ModuleId.WORKSPACE_INTELLIJ_READ, loadChildren, target))
        }
    }

    @Test
    fun `refresh child loading grants no other traversal or disk listing`() {
        for (target in listOf(
            JvmMember.of("com/intellij/openapi/vfs/VfsUtilCore", "iterateChildrenRecursively",
                "(Lcom/intellij/openapi/vfs/VirtualFile;Lcom/intellij/openapi/vfs/VirtualFileFilter;Lcom/intellij/openapi/roots/ContentIterator;)Z"),
            JvmMember.of("java/nio/file/Files", "walk", "(Ljava/nio/file/Path;[Ljava/nio/file/FileVisitOption;)Ljava/util/stream/Stream;"),
            JvmMember.of("java/io/File", "listFiles", "()[Ljava/io/File;"),
        )) assertInstanceOf<ArchitectureAdmission.Rejected>(admitTraversal(ModuleId.RUNTIME_HOSTED, loadChildren, target))
    }

    @Test
    fun `only the walks of model inputs visit the workspace, and only by their one tree walk`() {
        val files = "java/nio/file/Files"
        val tree = JvmMember.of(files, "walkFileTree",
            "(Ljava/nio/file/Path;Ljava/util/Set;ILjava/nio/file/FileVisitor;)Ljava/nio/file/Path;")
        val stream = JvmMember.of(files, "walk",
            "(Ljava/nio/file/Path;[Ljava/nio/file/FileVisitOption;)Ljava/util/stream/Stream;")
        fun caller(name: String) =
            JvmMember.of("io/github/amichne/kast/runtime/hosted/workspace/$name", "walk", "()V")
        for (walk in listOf(caller("BuildLogicWalk"), caller("CheckoutWalk"))) {
            assertInstanceOf<ArchitectureAdmission.Accepted>(admitTraversal(ModuleId.RUNTIME_HOSTED, walk, tree))
            assertInstanceOf<ArchitectureAdmission.Rejected>(admitTraversal(ModuleId.RUNTIME_HOSTED, walk, stream))
        }
        for (reader in listOf(caller("ImportedBuildLogic"), caller("ImportedCheckout")))
            assertInstanceOf<ArchitectureAdmission.Rejected>(admitTraversal(ModuleId.RUNTIME_HOSTED, reader, tree))
    }

    @Test
    fun `library refresh admits only its exact methods and their native targets`() {
        val owner = "io/github/amichne/kast/runtime/hosted/workspace/LibraryRefresh"
        val file = "com/intellij/openapi/vfs/VirtualFile"
        val compare = JvmMember.of(owner, "compareWithDisk", "(Ljava/util/List;)V")
        val entries = JvmMember.of(owner, "knownEntries", "(L$file;)Ljava/util/List;")
        val whole = JvmMember.of(owner, "refresh", "(Lio/github/amichne/kast/runtime/hosted/workspace/LibraryFiles;)V")
        val find =
            JvmMember.of(
                "com/intellij/openapi/vfs/LocalFileSystem",
                "refreshAndFindFileByPath",
                "(Ljava/lang/String;)L$file;",
            )
        val session = files.copy(descriptor = JvmDescriptor("(ZZLjava/lang/Runnable;Ljava/util/Collection;)V"))
        for (target in listOf(session, dirty)) {
            assertInstanceOf<ArchitectureAdmission.Accepted>(admitRefresh(ModuleId.RUNTIME_HOSTED, compare, target))
            assertInstanceOf<ArchitectureAdmission.Rejected>(admitRefresh(ModuleId.RUNTIME_HOSTED, whole, target))
            assertInstanceOf<ArchitectureAdmission.Rejected>(
                admitRefresh(ModuleId.WORKSPACE_INTELLIJ_READ, compare, target)
            )
        }
        assertInstanceOf<ArchitectureAdmission.Accepted>(admitRefresh(ModuleId.RUNTIME_HOSTED, whole, find))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admitRefresh(ModuleId.RUNTIME_HOSTED, compare, find))
        assertInstanceOf<ArchitectureAdmission.Accepted>(
            admitTraversal(ModuleId.RUNTIME_HOSTED, entries, visitChildren)
        )
        assertInstanceOf<ArchitectureAdmission.Rejected>(admitTraversal(ModuleId.RUNTIME_HOSTED, entries, children))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admitTraversal(ModuleId.RUNTIME_HOSTED, whole, visitChildren))
    }

    @Test
    fun `only the load of library names walks the recorded directories of a library`() {
        val owner = "io/github/amichne/kast/runtime/hosted/workspace/LibraryNames"
        val load = JvmMember.of(owner, "loadRecorded", "(Lcom/intellij/openapi/vfs/VirtualFile;)V")
        val whole = JvmMember.of(owner, "load", "(Ljava/util/List;)V")
        assertInstanceOf<ArchitectureAdmission.Accepted>(admitTraversal(ModuleId.RUNTIME_HOSTED, load, visitChildren))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admitTraversal(ModuleId.RUNTIME_HOSTED, load, children))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admitTraversal(ModuleId.RUNTIME_HOSTED, whole, visitChildren))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admitRefresh(ModuleId.RUNTIME_HOSTED, load, dirty))
    }

    @Test
    fun `Host bundle refresh admits only the exact submit method and native signatures`() {
        for (target in listOf(dirty, bundleFiles)) {
            assertInstanceOf<ArchitectureAdmission.Accepted>(admitRefresh(ModuleId.RUNTIME_HOSTED, bundleSubmit, target))
            assertInstanceOf<ArchitectureAdmission.Rejected>(admitRefresh(ModuleId.RUNTIME_HOSTED, bundleSubmit.copy(name = JvmMemberName("other")), target))
            assertInstanceOf<ArchitectureAdmission.Rejected>(admitRefresh(ModuleId.RUNTIME_HOSTED, bundleSubmit.copy(descriptor = JvmDescriptor("()V")), target))
            assertInstanceOf<ArchitectureAdmission.Rejected>(admitRefresh(ModuleId.RUNTIME_HOSTED, bundleSubmit, target.copy(descriptor = JvmDescriptor("()V"))))
        }
    }

    @Test
    fun `Host bundle authority grants no workspace import or other refresh entry points`() {
        for ((target, effect) in listOf(refresh to ForbiddenEffect.GRADLE_IMPORT, files to ForbiddenEffect.RECURSIVE_VFS_REFRESH,
            bundleFiles.copy(descriptor = JvmDescriptor("(Ljava/lang/Iterable;)V")) to ForbiddenEffect.RECURSIVE_VFS_REFRESH,
            JvmMember.of("com/intellij/openapi/vfs/VirtualFile", "refresh", "(ZZ)V") to ForbiddenEffect.RECURSIVE_VFS_REFRESH,
        )) assertInstanceOf<ArchitectureAdmission.Rejected>(admit(ModuleId.RUNTIME_HOSTED, bundleSubmit, target, setOf(effect)))
    }

    @Test
    fun `bundle refresh signatures remain forbidden to general runtime and read-only code`() {
        for (target in listOf(dirty, bundleFiles)) {
            assertInstanceOf<ArchitectureAdmission.Rejected>(admitRefresh(ModuleId.RUNTIME_HOSTED, JvmMember.of("io/github/amichne/kast/runtime/hosted/HostedSemanticServices", "effect", "()V"), target))
            assertInstanceOf<ArchitectureAdmission.Rejected>(admitRefresh(ModuleId.WORKSPACE_INTELLIJ_READ, bundleSubmit, target))
            assertInstanceOf<ArchitectureAdmission.Rejected>(admitRefresh(ModuleId.RUNTIME_HOSTED, JvmMember.of(refreshOwner, "effect", "()V"), bundleFiles))
        }
    }

    @Test
    fun `only explicit adapter calls may reload one linked build or refresh files`() {
        assertInstanceOf<ArchitectureAdmission.Accepted>(admit(ModuleId.RUNTIME_HOSTED, refreshOwner, refresh))
        assertInstanceOf<ArchitectureAdmission.Accepted>(admit(ModuleId.RUNTIME_HOSTED, refreshOwner, files))
        for (target in listOf(refresh, files, dirty)) {
            assertInstanceOf<ArchitectureAdmission.Accepted>(admit(ModuleId.RUNTIME_HOSTED, refreshOwner, target))
            assertInstanceOf<ArchitectureAdmission.Rejected>(admit(ModuleId.RUNTIME_HOSTED,
                "io/github/amichne/kast/runtime/hosted/HostedSemanticServices", target))
            assertInstanceOf<ArchitectureAdmission.Rejected>(admit(ModuleId.WORKSPACE_INTELLIJ_READ,
                "io/github/amichne/kast/workspace/intellij/read/PassiveRead", target))
        }
    }

    @Test
    fun `import callback admits only the platform future overload in the existing owner`() {
        val builder = "com/intellij/openapi/externalSystem/importing/ImportSpecBuilder"
        val future = JvmMember.of(builder, "withCallback", "(Ljava/util/concurrent/CompletableFuture;)L$builder;")
        val legacy = JvmMember.of(builder, "withCallback", "(Lcom/intellij/openapi/externalSystem/service/project/ExternalProjectRefreshCallback;)L$builder;")
        assertInstanceOf<ArchitectureAdmission.Accepted>(admit(ModuleId.RUNTIME_HOSTED, refreshOwner + "Kt", future))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admit(ModuleId.RUNTIME_HOSTED, refreshOwner + "Kt", legacy))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admit(ModuleId.RUNTIME_HOSTED,
            "io/github/amichne/kast/runtime/hosted/HostedSemanticServices", future))
    }

    @Test
    fun `initial link remains confined to the existing refresh owner`() {
        val link = JvmMember.of("com/intellij/openapi/externalSystem/util/ExternalSystemUtil", "linkExternalProject", "(Lcom/intellij/openapi/externalSystem/settings/ExternalProjectSettings;Lcom/intellij/openapi/externalSystem/importing/ImportSpecBuilder;)V")
        assertInstanceOf<ArchitectureAdmission.Accepted>(admit(ModuleId.RUNTIME_HOSTED, refreshOwner, link))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admit(ModuleId.WORKSPACE_INTELLIJ_READ, "io/github/amichne/kast/workspace/intellij/read/PassiveRead", link))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admit(ModuleId.RUNTIME_HOSTED, "io/github/amichne/kast/runtime/hosted/HostedSemanticServices", link))
    }

    @Test
    fun `managed import arguments belong only to the exact quiet import adapter`() {
        val builder = "com/intellij/openapi/externalSystem/importing/ImportSpecBuilder"
        val target = JvmMember.of(builder, "withArguments", "(Ljava/lang/String;)L$builder;")
        val caller = JvmMember.of(refreshOwner + "Kt", "quietWorkspaceImport",
            "(Lcom/intellij/openapi/project/Project;Ljava/util/concurrent/CompletableFuture;Z" +
                "Lio/github/amichne/kast/runtime/hosted/workspace/ManagedGradleTrustStore;" +
                "Lio/github/amichne/kast/runtime/hosted/workspace/BuildReadObserver;)L$builder;")
        assertInstanceOf<ArchitectureAdmission.Accepted>(admit(ModuleId.RUNTIME_HOSTED, caller, target))
        for (other in listOf(caller.copy(name = JvmMemberName("other")), caller.copy(descriptor = JvmDescriptor("()V")),
            JvmMember.of("io/github/amichne/kast/runtime/hosted/HostedSemanticServices", "effect", "()V"))) {
            assertInstanceOf<ArchitectureAdmission.Rejected>(admit(ModuleId.RUNTIME_HOSTED, other, target))
        }
        assertInstanceOf<ArchitectureAdmission.Rejected>(admit(ModuleId.WORKSPACE_INTELLIJ_READ, caller, target))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admit(ModuleId.RUNTIME_HOSTED, caller,
            target.copy(name = JvmMemberName("withVmOptions"))))
    }

    @Test
    fun `only the owner of unread source lists and reads files in the read module`() {
        val files = "java/nio/file/Files"
        val owner = "io/github/amichne/kast/workspace/intellij/read/UnreadSourceFiles"
        val walk = JvmMember.of(files, "walkFileTree", "(Ljava/nio/file/Path;Ljava/util/Set;ILjava/nio/file/FileVisitor;)Ljava/nio/file/Path;")
        val text = JvmMember.of(files, "readString", "(Ljava/nio/file/Path;)Ljava/lang/String;")
        val below = JvmMember.of(owner, "below", "(Ljava/nio/file/Path;)Ljava/util/List;")
        val passive = JvmMember.of("io/github/amichne/kast/workspace/intellij/read/PassiveRead", "below", "()V")
        assertInstanceOf<ArchitectureAdmission.Accepted>(admitTraversal(ModuleId.WORKSPACE_INTELLIJ_READ, below, walk))
        assertInstanceOf<ArchitectureAdmission.Accepted>(admit(ModuleId.WORKSPACE_INTELLIJ_READ, below, text, setOf(ForbiddenEffect.PHYSICAL_SOURCE_READ)))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admitTraversal(ModuleId.WORKSPACE_INTELLIJ_READ, passive, walk))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admit(ModuleId.WORKSPACE_INTELLIJ_READ, passive, text))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admitTraversal(ModuleId.WORKSPACE_INTELLIJ_READ,
            below.copy(name = JvmMemberName("other")), walk))
    }

    @Test
    fun `only the owner of unreadable libraries looks at library content in the read module`() {
        val module = ModuleId.WORKSPACE_INTELLIJ_READ
        val file = "com/intellij/openapi/vfs/VirtualFile"
        val content = JvmMember.of(file, "getInputStream", "()Ljava/io/InputStream;")
        val text = JvmMember.of("java/nio/file/Files", "readString", "(Ljava/nio/file/Path;)Ljava/lang/String;")
        val owner = "io/github/amichne/kast/workspace/intellij/read/UnreadableLibraries"
        val roots = JvmMember.of(owner, "isReadable", "(Ljava/lang/String;)Z")
        val version = JvmMember.of(owner, "hasKnownVersion", "(L$file;)Z")
        val passive = JvmMember.of("io/github/amichne/kast/workspace/intellij/read/PassiveRead", "isReadable", "()V")
        assertInstanceOf<ArchitectureAdmission.Accepted>(admitTraversal(module, roots, children))
        assertInstanceOf<ArchitectureAdmission.Accepted>(admitRead(version, content))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admitTraversal(module, version, children))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admitRead(roots, content))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admitRead(version, text))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admitTraversal(module, passive, children))
        assertInstanceOf<ArchitectureAdmission.Rejected>(admitTraversal(ModuleId.RUNTIME_HOSTED, roots, children))
    }

    @Test
    fun `refresh permission cannot open reconfigure rebuild or refresh all projects`() {
        for (target in listOf(
            refresh.copy(name = JvmMemberName("linkExternalProject")),
            refresh.copy(name = JvmMemberName("refreshProjects")),
            refresh.copy(name = JvmMemberName("refreshProjectForNewlyOpenedProject")),
            JvmMember.of("org/jetbrains/plugins/gradle/settings/GradleProjectSettings", "<init>", "()V"),
            JvmMember.of("com/intellij/openapi/project/ex/ProjectManagerEx", "openProject", "()V"),
            JvmMember.of("com/intellij/util/indexing/FileBasedIndex", "requestRebuild", "()V"),
        )) assertInstanceOf<ArchitectureAdmission.Rejected>(admit(ModuleId.RUNTIME_HOSTED, refreshOwner, target))
    }

    private fun admit(module: ModuleId, owner: String, target: JvmMember): ArchitectureAdmission {
        return admit(module, JvmMember.of(owner, "effect", "()V"), target)
    }

    private fun admitTraversal(module: ModuleId, caller: JvmMember, target: JvmMember): ArchitectureAdmission =
        admit(module, caller, target, setOf(ForbiddenEffect.REPOSITORY_TRAVERSAL))

    private fun admitRead(caller: JvmMember, target: JvmMember): ArchitectureAdmission =
        admit(
            module = ModuleId.WORKSPACE_INTELLIJ_READ,
            caller = caller,
            target = target,
            required = setOf(ForbiddenEffect.PHYSICAL_SOURCE_READ),
        )

    private fun admitRefresh(module: ModuleId, caller: JvmMember, target: JvmMember): ArchitectureAdmission =
        admit(module, caller, target, setOf(ForbiddenEffect.RECURSIVE_VFS_REFRESH))

    private fun admit(module: ModuleId, caller: JvmMember, target: JvmMember, required: Set<ForbiddenEffect> = emptySet()): ArchitectureAdmission {
        val architecture = assertInstanceOf<ArchitecturePolicyValidation.Valid>(KastArchitecturePolicy.validate()).architecture
        val policy = architecture.modules.getValue(module)
        val effects = EffectRules.classify(policy.role, caller, target)
        assertTrue(effects.isNotEmpty())
        assertTrue(effects.containsAll(required), "missing classified effect: $required for $target")
        return ArchitectureAdmission.evaluate(architecture, ObservedArchitecture(
            modules = architecture.modules.values.filter { it.lifecycle == ModuleLifecycle.ACTIVE }.mapTo(linkedSetOf(), ValidatedModulePolicy::id),
            projectDependencies = emptySet(),
            effects = effects.mapTo(linkedSetOf()) { EffectObservation(module, it, caller, target, caller) },
        ))
    }
}
