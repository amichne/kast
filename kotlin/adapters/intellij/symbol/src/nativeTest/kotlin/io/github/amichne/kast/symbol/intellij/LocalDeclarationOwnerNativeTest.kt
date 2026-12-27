@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.WorkAllowance
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.LocalDeclarationAddress
import io.github.amichne.kast.symbol.contract.LocalDeclarationKind
import io.github.amichne.kast.symbol.contract.LocalDeclarationProjectionFailure
import io.github.amichne.kast.symbol.contract.LocalPropertyMutability
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.LocalCompilerDeclaration
import java.nio.file.Path
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtProperty

class LocalDeclarationOwnerNativeTest : HeavyPlatformTestCase() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    override fun runInDispatchThread() = false

    fun testRunnerControlledLocalTypeProofExceedsDefaultWorkLimit() {
        val parameters = (0..130).joinToString { "p$it: Int" }
        val file = prepare("package proof\nfun owner() { fun local($parameters): Int = 0 }\n")
        ReadAction.run<RuntimeException> {
            val psi = psiManager.findFile(file) as KtFile
            val local = PsiTreeUtil.findChildrenOfType(psi, KtNamedFunction::class.java).single { it.name == "local" }
            analyze(local) {
                val declaration = LocalCompilerDeclaration.of(local.symbol).refined()
                assertEquals(
                    Refinement.Rejected(LocalDeclarationProjectionFailure.WorkLimitReached),
                    declaration.localDeclarationCompilerTypeProof(),
                )
                assertEquals(
                    Refinement.Refined(Unit),
                    declaration.localDeclarationCompilerTypeProof(WorkAllowance.Unlimited),
                )
                val identity = LocalDeclarationAddress.restoreFile("workspace", file.path).refined()
                assertTrue(
                    local.symbol.toCompilerProjection(
                        session = this,
                        observation = IntellijReadObservation.None,
                        file = identity,
                        workAllowance = WorkAllowance.Unlimited,
                    ) is IntellijCompilerSymbolProjectionResult.Projected
                )
            }
        }
    }

    fun testRunnerControlledLocalLexicalOwnersExceedDefaultDepth() {
        val nesting = 33
        val file =
            prepare(
                "package proof\nfun owner() { " +
                    "if (true) { ".repeat(nesting) +
                    "val item = 1" +
                    " }".repeat(nesting) +
                    " }\n"
            )
        ReadAction.run<RuntimeException> {
            val psi = psiManager.findFile(file) as KtFile
            val property = PsiTreeUtil.findChildrenOfType(psi, KtProperty::class.java).single { it.name == "item" }
            val identity = LocalDeclarationAddress.restoreFile("workspace", file.path).refined()
            analyze(property) {
                assertEquals(
                    IntellijCompilerSymbolProjectionResult.Rejected(IntellijSymbolSelectorRejection.WORK_LIMIT_REACHED),
                    property.symbol.toCompilerProjection(this, IntellijReadObservation.None, identity),
                )
                val projected =
                    property.symbol.toCompilerProjection(
                        session = this,
                        observation = IntellijReadObservation.None,
                        file = identity,
                        workAllowance = WorkAllowance.Unlimited,
                    )
                assertTrue(projected is IntellijCompilerSymbolProjectionResult.Projected)
                val signature = (projected as IntellijCompilerSymbolProjectionResult.Projected).projection.signature
                assertTrue(signature is CanonicalCompilerSignature.LocalProperty)
                assertEquals(
                    nesting + 1,
                    (signature as CanonicalCompilerSignature.LocalProperty).address.lexicalOwners.size,
                )
            }
        }
    }

    fun testLambdaLocalPropertyKeepsItsNamedCompilerOwner() =
        assertProperty("fun owner() { scope { val item = 1; item.hashCode() } }")

    fun testAnonymousFunctionLocalPropertyKeepsItsNamedCompilerOwner() =
        assertProperty("fun owner() { (fun() { val item = 1; item.hashCode() })() }")

    fun testNamedLocalFunctionRemainsTheNearestCompilerOwner() {
        val owner = "fun nested() { val item = 1; item.hashCode() }"
        assertProperty("fun owner() { $owner; nested() }", owner)
    }

    fun testConstructorRemainsTheNearestCompilerOwner() {
        val owner = "constructor() { val item = 1; item.hashCode() }"
        assertProperty("class Owner { $owner }", owner)
    }

    fun testAnonymousObjectRemainsTheNearestCompilerOwner() {
        val owner = "object { init { val item = 1; item.hashCode() } }"
        assertProperty("fun owner() { val holder = $owner; holder.hashCode() }", owner)
    }

    fun testAnonymousObjectMemberPropertyIsAddressedByItsObject() {
        val owner = "object { val item = 1 }"
        // A member sits directly in its object, so no lexical scope separates them.
        assertTrue(projectedProperty("fun owner() = $owner", owner).address.lexicalOwners.isEmpty())
    }

    fun testSoleStatementLambdaLocalPropertyHasTheLambdaBodyAsItsInnerScope() {
        val local = projectedProperty("fun owner() { scope { val item = 1 } }")
        // The lambda body holds only the property, so the innermost scope has the property's own range.
        assertEquals(local.address.range, local.address.lexicalOwners.last())
    }

    fun testAnonymousObjectInSoleStatementLambdaAddressesItsMember() {
        val owner = "object { val item = 1 }"
        assertTrue(projectedProperty("fun owner() { scope { $owner } }", owner).address.lexicalOwners.isEmpty())
    }

    fun testDefaultValueLambdaLocalPropertyBelongsToItsFunction() =
        assertProperty("fun owner(block: () -> Unit = { val item = 1; item.hashCode() }) { block() }")

    fun testConstructorDefaultValueLambdaLocalPropertyBelongsToItsConstructor() {
        val owner = "(val block: () -> Unit = { val item = 1; item.hashCode() })"
        assertProperty("class Owner$owner", owner)
    }

    fun testNamedLocalClassBelongsToItsFunction() {
        val owner = "fun owner() { class Item(val value: Int) }"
        val signature = projected<KtClass>(owner, "class Item(val value: Int)")
        assertTrue(signature is CanonicalCompilerSignature.LocalClass)
        assertAddress((signature as CanonicalCompilerSignature.LocalClass).address, LocalDeclarationKind.CLASS, owner)
    }

    fun testMembersOfALocalClassBelongToTheirClass() {
        val owner = "class Item(val value: Int) {\n fun read() = value\n val copied = value\n}"
        val declaration = "fun owner() { $owner }"
        val function = projected<KtNamedFunction>(declaration, "fun read() = value")
        assertTrue(function is CanonicalCompilerSignature.LocalFunction)
        assertAddress(
            (function as CanonicalCompilerSignature.LocalFunction).address,
            LocalDeclarationKind.FUNCTION,
            owner,
        )
        val property = projected<KtProperty>(declaration, "val copied = value")
        assertTrue(property is CanonicalCompilerSignature.LocalProperty)
        assertAddress(
            (property as CanonicalCompilerSignature.LocalProperty).address,
            LocalDeclarationKind.PROPERTY,
            owner,
        )
    }

    fun testConstructorOfALocalClassIsNotAFunction() {
        val owner = "class Item(val value: Int)"
        val signature = projected<KtPrimaryConstructor>("fun owner() { $owner }", "(val value: Int)")
        assertTrue(signature is CanonicalCompilerSignature.LocalFunction)
        assertAddress(
            (signature as CanonicalCompilerSignature.LocalFunction).address,
            LocalDeclarationKind.CONSTRUCTOR,
            owner,
        )
    }

    private fun assertAddress(address: LocalDeclarationAddress, kind: LocalDeclarationKind, owner: String) {
        assertEquals(kind, address.kind)
        assertEquals(owner.length, address.ownerRange.endExclusive - address.ownerRange.startInclusive)
    }

    private inline fun <reified Declaration : KtDeclaration> projected(
        declaration: String,
        text: String,
    ): CanonicalCompilerSignature {
        val file = source(declaration)
        return ReadAction.compute<CanonicalCompilerSignature, RuntimeException> {
            val psi = psiManager.findFile(file) as KtFile
            val target = PsiTreeUtil.findChildrenOfType(psi, Declaration::class.java).single { it.text == text }
            val identity = LocalDeclarationAddress.restoreFile("workspace", file.path).refined()
            val result =
                analyze(target) { target.symbol.toCompilerProjection(this, IntellijReadObservation.None, identity) }
            assertTrue(
                "Expected the exact local declaration, received $result",
                result is IntellijCompilerSymbolProjectionResult.Projected,
            )
            (result as IntellijCompilerSymbolProjectionResult.Projected).projection.signature
        }
    }

    private fun source(declaration: String): VirtualFile {
        // One test reads several declarations of the same source.
        val existing = getOrCreateProjectBaseDir().findChild("src")?.findChild("Owners.kt")
        return existing ?: prepare("package proof\n$declaration\n")
    }

    private fun assertProperty(declaration: String, owner: String = declaration) =
        assertTrue(projectedProperty(declaration, owner).address.lexicalOwners.isNotEmpty())

    private fun projectedProperty(
        declaration: String,
        owner: String = declaration,
    ): CanonicalCompilerSignature.LocalProperty {
        val source = "package proof\nfun scope(block: () -> Unit) { block() }\n$declaration\n"
        val file = prepare(source)
        return ReadAction.compute<CanonicalCompilerSignature.LocalProperty, RuntimeException> {
            val psi = psiManager.findFile(file) as KtFile
            val property = PsiTreeUtil.findChildrenOfType(psi, KtProperty::class.java).single { it.name == "item" }
            val identity = LocalDeclarationAddress.restoreFile("workspace", file.path).refined()
            val result =
                analyze(property) { property.symbol.toCompilerProjection(this, IntellijReadObservation.None, identity) }
            assertTrue(
                "Expected the exact local property, received $result",
                result is IntellijCompilerSymbolProjectionResult.Projected,
            )
            val signature = (result as IntellijCompilerSymbolProjectionResult.Projected).projection.signature
            assertTrue(signature is CanonicalCompilerSignature.LocalProperty)
            val local = signature as CanonicalCompilerSignature.LocalProperty
            assertEquals(LocalPropertyMutability.VAL, local.mutability)
            assertEquals(LocalDeclarationKind.PROPERTY, local.address.kind)
            val propertyStart = source.indexOf("val item = 1")
            assertEquals(propertyStart, local.address.range.startInclusive)
            assertEquals(propertyStart + "val item = 1".length, local.address.range.endExclusive)
            val ownerStart = source.indexOf(owner)
            assertEquals(ownerStart, local.address.ownerRange.startInclusive)
            assertEquals(ownerStart + owner.length, local.address.ownerRange.endExclusive)
            local
        }
    }

    private fun prepare(source: String): VirtualFile {
        lateinit var file: VirtualFile
        ApplicationManager.getApplication().invokeAndWait {
            val sdk = JavaSdk.getInstance().createJdk("local-owner-jdk", System.getProperty("java.home"), false)
            registerTestProjectJdk(sdk)
            WriteCommandAction.runWriteCommandAction(project) {
                val root = getOrCreateProjectBaseDir().createChildDirectory(this, "src")
                ModuleRootModificationUtil.updateModel(module) { model ->
                    model.sdk = sdk
                    model.addContentEntry(root).addSourceFolder(root, false)
                    val library = model.moduleLibraryTable.createLibrary("local-owner-stdlib")
                    val roots = library.modifiableModel
                    val stdlib = Path.of(PathManager.getHomePath(), "plugins/Kotlin/kotlinc/lib/kotlin-stdlib.jar")
                    roots.addRoot("jar://$stdlib!/", OrderRootType.CLASSES)
                    roots.commit()
                }
                file = root.createChildData(this, "Owners.kt")
                file.setBinaryContent(source.toByteArray())
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        return file
    }

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Invalid native local-owner fixture: $failure")
        }
}
