package support.architecture

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import java.nio.file.Files
import java.nio.file.Path

class JvmSourceAttributionTest {
    @Test
    fun `nested lambda class effect is attributed to its enclosing source member`() {
        val effect = singleWrite(
            scan(
                ModuleId.DISTRIBUTION_CLI,
                declaredClass(SKILL_EXPORT),
                lambdaClass("$SKILL_EXPORT\$discardSkillStage\$1", JvmMember.of(SKILL_EXPORT, "discardSkillStage", PATH_TO_UNIT)),
                lambdaClass(
                    "$SKILL_EXPORT\$discardSkillStage\$1\$1",
                    JvmMember.of("$SKILL_EXPORT\$discardSkillStage\$1", "invoke", PATH_TO_UNIT),
                    deletes = true,
                ),
            ),
        )

        assertEquals(JvmMember.of(SKILL_EXPORT, "discardSkillStage", PATH_TO_UNIT), effect.caller)
        assertEquals(JvmMember.of("$SKILL_EXPORT\$discardSkillStage\$1\$1", "invoke", PATH_TO_UNIT), effect.compiledCaller)
    }

    @Test
    fun `allowance on the source class admits a lambda it declares and no other`() {
        val allowed = scan(
            ModuleId.DISTRIBUTION_CLI,
            declaredClass(SKILL_EXPORT),
            lambdaClass("$SKILL_EXPORT\$discardSkillStage\$1", JvmMember.of(SKILL_EXPORT, "discardSkillStage", PATH_TO_UNIT), deletes = true),
        )
        val unlisted = "io/github/amichne/kast/distribution/cli/UnlistedKt"
        val forbidden = scan(
            ModuleId.DISTRIBUTION_CLI,
            declaredClass(unlisted),
            lambdaClass("$unlisted\$discard\$1", JvmMember.of(unlisted, "discard", PATH_TO_UNIT), deletes = true),
        )

        assertEquals(ArchitectureAdmission.Accepted, admit(allowed))
        val rejected = assertInstanceOf<ArchitectureAdmission.Rejected>(admit(forbidden))
        assertEquals(setOf(ArchitectureViolation.ForbiddenEffectUse(singleWrite(forbidden))), rejected.violations)
    }

    @Test
    fun `invokedynamic lambda body is attributed to the member that links it`() {
        val owner = "fixture/IndyOwner"
        val effect = singleWrite(scan(ModuleId.INDEXER, indyLambdaClass(owner)))

        assertEquals(JvmMember.of(owner, "work", "()V"), effect.caller)
        assertEquals(JvmMember.of(owner, "work\$lambda\$0", "()V"), effect.compiledCaller)
    }

    @Test
    fun `compiled Kotlin anonymous object is attributed to its declaring function`() {
        val anonymous = AnonymousObjectFixture().deleter(Path.of("unused")).javaClass
        val effect = singleWrite(scan(ModuleId.INDEXER, classBytes(AnonymousObjectFixture::class.java), classBytes(anonymous)))

        assertEquals(
            JvmMember.of(internalName(AnonymousObjectFixture::class.java), "deleter", RUNNABLE_FACTORY),
            effect.caller,
        )
        assertEquals(JvmClassName(internalName(anonymous)), effect.compiledCaller.owner)
    }

    @Test
    fun `compiled Kotlin SAM lambda is attributed to its declaring function under either lowering`() {
        val owner = internalName(SamLambdaFixture::class.java)
        // A class lowering emits a lambda class file; an `invokedynamic` lowering spins a hidden class at run time.
        val lambda = SamLambdaFixture().deleter(Path.of("unused")).javaClass
        val classes = listOfNotNull(SamLambdaFixture::class.java, lambda.takeUnless(Class<*>::isHidden)).map(::classBytes)
        val effect = singleWrite(scan(ModuleId.INDEXER, *classes.toTypedArray()))

        assertEquals(JvmMember.of(owner, "deleter", RUNNABLE_FACTORY), effect.caller)
        assertTrue(effect.compiledCaller != effect.caller, "expected a compiler-synthesized body: ${effect.compiledCaller}")
    }

    @Test
    fun `cyclic compiler enclosure is a closed scan failure`() {
        val first = "fixture/Cycle\$1"
        val second = "fixture/Cycle\$2"
        val failed = assertInstanceOf<BytecodeScanOutcome.Failed>(
            JvmEffectScanner.scanBytes(
                module(ModuleId.INDEXER),
                listOf(
                    lambdaClass(first, JvmMember.of(second, "invoke", PATH_TO_UNIT), deletes = true),
                    lambdaClass(second, JvmMember.of(first, "invoke", PATH_TO_UNIT)),
                ),
            ),
        )

        assertEquals(
            listOf(BytecodeScanFailure.CyclicSourceAttribution(setOf(JvmClassName(first), JvmClassName(second)))),
            failed.failures(),
        )
    }

    @Test
    fun `allowance naming a compiler-synthesized class is rejected`() {
        val synthesized = listOf(
            "$SKILL_EXPORT\$discardSkillStage\$1\$1",
            "$SKILL_EXPORT\$discardSkillStage\$lambda\$0",
            "$SKILL_EXPORT\$discardSkillStage\$\$inlined\$forEach\$1",
        ).map(::JvmClassName)
        val definition = KastArchitecturePolicy.definition()
        val injected = definition.copy(modules = definition.modules.map { module ->
            if (module.id != ModuleId.DISTRIBUTION_CLI) return@map module
            module.copy(
                allowedScopedEffectCallers = module.allowedScopedEffectCallers +
                    (ForbiddenEffect.FILESYSTEM_WRITE to module.allowedScopedEffectCallers.getValue(ForbiddenEffect.FILESYSTEM_WRITE) + synthesized),
            )
        })

        val invalid = assertInstanceOf<ArchitecturePolicyValidation.Invalid>(ArchitecturePolicyValidator.validate(injected))

        assertEquals(
            synthesized.map { ArchitecturePolicyFailure.CompilerSynthesizedScopedEffectCaller(ModuleId.DISTRIBUTION_CLI, ForbiddenEffect.FILESYSTEM_WRITE, it) },
            invalid.failures,
        )
    }

    @Test
    fun `source class names are not compiler-synthesized`() {
        listOf(SKILL_EXPORT, "fixture/Owner\$Companion", "fixture/InstallationLayout\$Management").forEach {
            assertFalse(JvmClassName(it).isCompilerSynthesized(), it)
        }
        assertTrue(JvmClassName("fixture/IdeLifecycleNative\$close\$result\$1").isCompilerSynthesized())
    }

    private fun scan(module: ModuleId, vararg classes: HostedReadClassBytes): Set<EffectObservation> =
        assertInstanceOf<BytecodeScanOutcome.Scanned>(JvmEffectScanner.scanBytes(module(module), classes.asList())).effects()

    private fun singleWrite(effects: Set<EffectObservation>): EffectObservation =
        effects.single { it.effect == ForbiddenEffect.FILESYSTEM_WRITE }

    private fun admit(effects: Set<EffectObservation>): ArchitectureAdmission {
        val architecture = assertInstanceOf<ArchitecturePolicyValidation.Valid>(KastArchitecturePolicy.validate()).architecture
        return ArchitectureAdmission.evaluate(
            architecture,
            ObservedArchitecture(
                modules = architecture.modules.values.filter { it.lifecycle == ModuleLifecycle.ACTIVE }
                    .mapTo(linkedSetOf(), ValidatedModulePolicy::id),
                projectDependencies = emptySet(),
                effects = effects,
            ),
        )
    }

    private fun module(id: ModuleId): ValidatedModulePolicy =
        assertInstanceOf<ArchitecturePolicyValidation.Valid>(KastArchitecturePolicy.validate()).architecture.modules.getValue(id)

    private fun declaredClass(name: String): HostedReadClassBytes = HostedReadClassBytes.capture(
        "$name.class",
        ClassWriter(0).apply {
            visit(Opcodes.V17, Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL, name, null, "java/lang/Object", null)
            visitEnd()
        }.toByteArray(),
    )

    /** A class shaped like a compiled Kotlin lambda: anonymous, with an `EnclosingMethod` attribute. */
    private fun lambdaClass(name: String, enclosing: JvmMember, deletes: Boolean = false): HostedReadClassBytes =
        HostedReadClassBytes.capture(
            "$name.class",
            ClassWriter(0).apply {
                visit(Opcodes.V17, Opcodes.ACC_FINAL or Opcodes.ACC_SUPER, name, null, "java/lang/Object", null)
                visitOuterClass(enclosing.owner.internalName, enclosing.name.value, enclosing.descriptor.value)
                visitInnerClass(name, null, null, Opcodes.ACC_FINAL or Opcodes.ACC_STATIC)
                visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL, "invoke", PATH_TO_UNIT, null, null).apply {
                    visitCode()
                    if (deletes) {
                        visitVarInsn(Opcodes.ALOAD, 1)
                        visitMethodInsn(Opcodes.INVOKESTATIC, "java/nio/file/Files", "delete", PATH_TO_UNIT, false)
                    }
                    visitInsn(Opcodes.RETURN)
                    visitMaxs(1, 2)
                    visitEnd()
                }
                visitEnd()
            }.toByteArray(),
        )

    /** A class whose `work` links a synthetic body through `LambdaMetafactory`, as `-Xlambdas=indy` compiles. */
    private fun indyLambdaClass(owner: String): HostedReadClassBytes = HostedReadClassBytes.capture(
        "$owner.class",
        ClassWriter(0).apply {
            visit(Opcodes.V17, Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL, owner, null, "java/lang/Object", null)
            visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "work", "()V", null, null).apply {
                visitCode()
                visitInvokeDynamicInsn(
                    "run",
                    "()Ljava/lang/Runnable;",
                    Handle(
                        Opcodes.H_INVOKESTATIC,
                        "java/lang/invoke/LambdaMetafactory",
                        "metafactory",
                        "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;" +
                            "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)" +
                            "Ljava/lang/invoke/CallSite;",
                        false,
                    ),
                    Type.getType("()V"),
                    Handle(Opcodes.H_INVOKESTATIC, owner, "work\$lambda\$0", "()V", false),
                    Type.getType("()V"),
                )
                visitInsn(Opcodes.POP)
                visitInsn(Opcodes.RETURN)
                visitMaxs(1, 0)
                visitEnd()
            }
            visitMethod(
                Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_SYNTHETIC,
                "work\$lambda\$0",
                "()V",
                null,
                null,
            ).apply {
                visitCode()
                visitInsn(Opcodes.ACONST_NULL)
                visitMethodInsn(Opcodes.INVOKESTATIC, "java/nio/file/Files", "delete", PATH_TO_UNIT, false)
                visitInsn(Opcodes.RETURN)
                visitMaxs(1, 0)
                visitEnd()
            }
            visitEnd()
        }.toByteArray(),
    )

    private fun classBytes(type: Class<*>): HostedReadClassBytes {
        val resource = "/${internalName(type)}.class"
        val bytes = type.getResourceAsStream(resource).use { input ->
            requireNotNull(input) { "missing fixture bytecode: $resource" }.readBytes()
        }
        return HostedReadClassBytes.capture("${internalName(type)}.class", bytes)
    }

    private fun internalName(type: Class<*>): String = type.name.replace('.', '/')

    private class AnonymousObjectFixture {
        fun deleter(path: Path): Runnable = object : Runnable {
            override fun run() {
                Files.deleteIfExists(path)
            }
        }
    }

    private class SamLambdaFixture {
        fun deleter(path: Path): Runnable = Runnable { Files.deleteIfExists(path) }
    }

    private companion object {
        const val SKILL_EXPORT = "io/github/amichne/kast/distribution/cli/SkillExportKt"
        const val PATH_TO_UNIT = "(Ljava/nio/file/Path;)V"
        const val RUNNABLE_FACTORY = "(Ljava/nio/file/Path;)Ljava/lang/Runnable;"
    }
}
