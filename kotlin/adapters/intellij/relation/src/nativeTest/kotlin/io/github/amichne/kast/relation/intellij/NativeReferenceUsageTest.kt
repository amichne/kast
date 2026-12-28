package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationReferenceUsage
import io.github.amichne.kast.relation.contract.RelationReferenceUsage.CALL
import io.github.amichne.kast.relation.contract.RelationReferenceUsage.DOCUMENTATION
import io.github.amichne.kast.relation.contract.RelationReferenceUsage.FUNCTION_VALUE
import io.github.amichne.kast.relation.contract.RelationReferenceUsage.MENTION
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import java.nio.file.Path
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtPrimaryConstructor

/**
 * A reference occurrence states if it calls its target. Each case lists every occurrence in source order, by the text
 * from the occurrence to the end of its line, so two occurrences on one line stay apart.
 */
class NativeReferenceUsageTest : NativeConventionFixture() {
    override val fixtureSdkName = "reference-usage-jdk"

    fun testKotlinCallsLinksAndMentionsOfOneOverloadStayApart() =
        assertUsages(
            { kotlin("save") { it.text.contains("value: String") } },
            "save] here. */" to DOCUMENTATION,
            "save(\"a\"); save(\"b\") }" to CALL,
            "save(\"b\") }" to CALL,
            "save(value = \"named\") // not [save]" to CALL,
            "save(\"after a comment\")" to CALL,
            "save(\"continued\"))" to CALL,
            "save(it) }" to CALL,
            "save)" to FUNCTION_VALUE,
            "save)" to FUNCTION_VALUE,
            "save(\"java\");" to CALL,
            "save(\"value\");" to CALL,
            "save(\"other\"); }" to CALL,
            "save; }" to FUNCTION_VALUE,
            "save(String)} is documentation. */" to DOCUMENTATION,
        )

    fun testAConventionCallHasNoCallExpression() =
        assertUsages({ kotlin("plus") { true } }, "+ 1" to CALL, "+= 2" to CALL, "plus(3)" to CALL)

    fun testAnInvokeOperatorIsACallOfTheOperator() =
        assertUsages({ kotlin("invoke") { it.text.contains("step") } }, "price(4)" to CALL, "invoke(5)" to CALL)

    fun testAConstructorIsCalledByASupertypeEntryADelegationAndNew() =
        assertUsages(
            { kotlinFile().constructorOf("Price") },
            "Price(amount + step)" to CALL,
            "Price(0) {" to CALL,
            "Price(1)" to CALL,
            "Price)" to FUNCTION_VALUE,
            "Price(6); }" to CALL,
            "new; }" to FUNCTION_VALUE,
        )

    /** No code runs an annotation constructor, also not one inside another annotation. */
    fun testAnAnnotationMentionsItsConstructor() =
        assertUsages(
            { kotlinFile().constructorOf("Audited") },
            "Audited(\"x\")" to MENTION,
            "Audited(\"nested\"), Audited(\"list\")])" to MENTION,
            "Audited(\"list\")])" to MENTION,
        )

    /** A class, a property and an object are not functions. A call through their names calls another declaration. */
    fun testOnlyAFunctionAConstructorOrAMethodIsCalled() {
        assertUsages({ kotlin("handler") { true } }, "handler(\"stored\")" to MENTION)
        assertUsages({ kotlin("Registry") { true } }, "Registry(7)" to MENTION)
    }

    fun testKotlinPropertySyntaxCallsTheJavaAccessor() {
        assertUsages(
            { javaMethod("getLabel") },
            "label" to CALL,
            "label += \"!\" }" to CALL,
            "getLabel; }" to FUNCTION_VALUE,
        )
        assertUsages(
            { javaMethod("setLabel") },
            "label = \"new\" }" to CALL,
            "label += \"!\" }" to CALL,
        )
    }

    private fun assertUsages(subject: () -> PsiNamedElement, vararg expected: Pair<String, RelationReferenceUsage>) {
        val fixture = usageFixture()
        val read = fixture.relation(RelationMeaning.References, fixture.request.budget.withEveryRow(), subject)
        assertTrue("Expected a complete reference read, received $read", read is RelationCompilation.Complete)
        val actual =
            (read as RelationCompilation.Complete)
                .batch
                .referenceOccurrences
                .map { Triple(sourceOf(it.occurrence.file), it.occurrence.range.startInclusive, it.usage) }
                .sortedWith(compareBy({ it.first.first }, { it.second }))
                .map { (file, start, usage) -> file.second.substring(start).substringBefore('\n') to usage }
        assertEquals(expected.toList().joinToString("\n"), actual.joinToString("\n"))
    }

    /** The Kotlin source sorts before the Java source. */
    private fun sourceOf(file: SymbolDiscoveryFileIdentity): Pair<Int, String> {
        val path = Path.of((file as SymbolDiscoveryFileIdentity.Workspace).path.value)
        val source = checkNotNull(LocalFileSystem.getInstance().findFileByNioFile(path))
        return (if (source.extension == "kt") 0 else 1) to runReadAction { VfsUtilCore.loadText(source) }
    }

    private lateinit var prepared: NativeReferenceFixture

    private fun usageFixture(): NativeReferenceFixture {
        if (::prepared.isInitialized) return prepared
        prepared = conventionFixture(KOTLIN)
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                val sources = prepared.callerFile.parent
                sources.createChildData(this, "Bean.java").setBinaryContent(JAVA_BEAN.toByteArray())
                sources.createChildData(this, "Uses.java").setBinaryContent(JAVA_USES.toByteArray())
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        return prepared
    }

    private fun kotlinFile(): KtFile = psiManager.findFile(prepared.callerFile) as KtFile

    private fun kotlin(name: String, select: (KtNamedDeclaration) -> Boolean): KtNamedDeclaration =
        PsiTreeUtil.collectElementsOfType(kotlinFile(), KtNamedDeclaration::class.java).single {
            it.name == name && it !is KtPrimaryConstructor && select(it)
        }

    private fun KtFile.constructorOf(name: String): KtPrimaryConstructor =
        PsiTreeUtil.collectElementsOfType(this, KtPrimaryConstructor::class.java).single {
            it.getContainingClassOrObject().name == name
        }

    private fun javaMethod(name: String): PsiMethod {
        val bean = checkNotNull(psiManager.findFile(checkNotNull(prepared.callerFile.parent.findChild("Bean.java"))))
        return PsiTreeUtil.collectElementsOfType(bean, PsiMethod::class.java).single { it.name == name }
    }
}

/** The fixture request keeps eight rows; one case lists more. */
private const val ROW_LIMIT = 64

private fun RelationBudget.withEveryRow(): RelationBudget {
    val rows = ResultLimit.parse(ROW_LIMIT).nativeRefined()
    return RelationBudget(resources.nativeBounded().copy(resultLimit = rows), returnedBytes)
}

private val KOTLIN =
    """
    package consumer
    fun save(value: String): Int = 0
    fun save(value: Int): Int = value
    fun apply(action: (String) -> Int): Int = action("x")
    /** See [save] here. */
    fun twice() { save("a"); save("b") }
    fun named() = save(value = "named") // not [save]
    fun commented() = /* note */ save("after a comment")
    fun continued() = 2
        .times(save("continued"))
    fun other() = save(1)
    fun nested() = apply { save(it) }
    fun reference() = apply(::save)
    inline fun inlined(action: (String) -> Int): Int = action("x")
    fun inlinedReference() = inlined(::save)
    val handler: (String) -> Int = { 1 }
    fun stored() = handler("stored")
    open class Price(val amount: Int) {
        operator fun plus(step: Int): Price = Price(amount + step)
        operator fun invoke(step: Int): Int = step
    }
    class Free : Price(0) {
        fun other() = 1
    }
    fun added() = Price(1)
    fun operators(first: Price) {
        var price = first + 1
        price += 2
        price.plus(3)
        price(4)
        price.invoke(5)
    }
    fun factory(make: (Int) -> Price) = make(1)
    fun constructorReference() = factory(::Price)
    annotation class Audited(val by: String)
    @Audited("x")
    fun annotated() = 1
    annotation class Reviews(val all: Array<Audited>)
    @Reviews([Audited("nested"), Audited("list")])
    fun annotatedTwice() = 1
    object Registry { operator fun invoke(key: Int) = key }
    fun lookup() = Registry(7)
    fun readsLabel(bean: Bean) = bean.label
    fun writesLabel(bean: Bean) { bean.label = "new" }
    fun appendsLabel(bean: Bean) { bean.label += "!" }
    """
        .trimIndent()

private val JAVA_BEAN =
    """
    package consumer;
    public class Bean {
        public String getLabel() { return ""; }
        public void setLabel(String label) {}
    }
    """
        .trimIndent()

private val JAVA_USES =
    """
    package consumer;
    import java.util.function.Function;
    public class Uses {
        int saves() {
            CallerKt.save("java");
            return CallerKt.save("value");
        }
        Object price() { return new Price(6); }
        int both() { return CallerKt.save(1) + CallerKt.save("other"); }
        Function<String, Integer> reference() { return CallerKt::save; }
        Function<Bean, String> getter() { return Bean::getLabel; }
        Function<Integer, Object> constructor() { return Price::new; }
        /** {@link CallerKt#save(String)} is documentation. */
        void linked() {}
    }
    """
        .trimIndent()
