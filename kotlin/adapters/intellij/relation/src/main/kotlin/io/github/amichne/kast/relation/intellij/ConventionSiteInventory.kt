package io.github.amichne.kast.relation.intellij

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiForeachStatement
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiRecordComponent
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiResourceListElement
import com.intellij.psi.search.FileTypeIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.tree.IElementType
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadSearch
import io.github.amichne.kast.workspace.intellij.read.call
import io.github.amichne.kast.workspace.intellij.read.search
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.lexer.KtSingleValueToken
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtOperationReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyDelegate
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtUnaryExpression
import org.jetbrains.kotlin.psi.KtWhenConditionWithExpression

/**
 * The syntax that can call one convention subject. The subject's name fixes it, so no site needs K2 work to enter the
 * inventory. Each variant admits every element that the compiler can resolve to the subject in that role, and may admit
 * more; K2 confirmation decides each admitted site.
 */
internal sealed interface ConventionSiteSyntax {
    /** Text that the file of every admitted site contains. With none, every Kotlin file is a candidate. */
    val spellings: List<String>

    /** The language whose files can hold the syntax. */
    val fileType: FileType
        get() = KotlinFileType.INSTANCE

    /** The references that prove the calls of an admitted element. */
    fun references(element: PsiElement): List<PsiReference> = element.conventionReferences()

    fun admits(element: PsiElement): Boolean

    /** An operator token that calls a function, as `a < b` calls `compareTo`. */
    data class Operation(val tokens: Map<IElementType, String>) : ConventionSiteSyntax {
        override val spellings: List<String>
            get() = tokens.values.toList()

        override fun admits(element: PsiElement): Boolean =
            element is KtOperationReferenceExpression &&
                element.getReferencedNameElementType() in tokens &&
                element.conventionRoles().isNotEmpty()
    }

    /** `a[i]`, with or without a write. */
    data object IndexedRead : ConventionSiteSyntax {
        override val spellings = listOf("[")

        override fun admits(element: PsiElement): Boolean = element is KtArrayAccessExpression
    }

    /**
     * `a[i] = x` calls `set` at the indexed site. `a[i] += x` and `a[i]++` call it at the operator, and the indexed
     * site there calls only `get`.
     */
    data object IndexedWrite : ConventionSiteSyntax {
        override val spellings = listOf("[")

        override fun admits(element: PsiElement): Boolean =
            when (element) {
                is KtArrayAccessExpression -> element.writingOperation()?.getReferencedNameElementType() == KtTokens.EQ
                is KtOperationReferenceExpression ->
                    element.getReferencedNameElementType() in WRITE_BACK_TOKENS &&
                        element.operand() is KtArrayAccessExpression
                else -> false
            }
    }

    /** A `for` loop calls `iterator`, `hasNext` and `next`. */
    data object Loop : ConventionSiteSyntax {
        override val spellings = listOf("for")

        override fun admits(element: PsiElement): Boolean = element is KtForExpression
    }

    /** A property delegate. Only a `var` delegate calls `setValue`. */
    data class Delegate(val writes: Boolean) : ConventionSiteSyntax {
        override val spellings = listOf("by")

        override fun admits(element: PsiElement): Boolean =
            element is KtPropertyDelegate && (!writes || (element.parent as? KtProperty)?.isVar == true)
    }

    /** Any call expression can call `invoke` on the value of its callee. */
    data object Invocation : ConventionSiteSyntax {
        override val spellings = emptyList<String>()

        override fun admits(element: PsiElement): Boolean = element is KtCallExpression
    }

    /** The destructuring entry at [position], from zero, calls `component{position + 1}`. */
    data class Destructuring(val position: Int) : ConventionSiteSyntax {
        override val spellings = emptyList<String>()

        override fun admits(element: PsiElement): Boolean =
            element is KtDestructuringDeclarationEntry && element.calledPosition() == position
    }

    /** `when (value) { other -> … }` calls `equals`. */
    data object WhenEquality : ConventionSiteSyntax {
        override val spellings = listOf("when")

        override fun admits(element: PsiElement): Boolean =
            element is KtWhenConditionWithExpression && element.comparedWhen() != null
    }

    /** A Java statement that calls a method of its value: a loop calls `iterator`, and a resource calls `close`. */
    data class JavaStatement(val keyword: String, val statement: Class<out PsiElement>) : ConventionSiteSyntax {
        override val spellings = listOf(keyword)
        override val fileType: FileType
            get() = JavaFileType.INSTANCE

        override fun admits(element: PsiElement): Boolean =
            statement.isInstance(element) && element.javaImplicitCalls().isNotEmpty()

        override fun references(element: PsiElement): List<PsiReference> = element.javaImplicitCalls()
    }

    companion object {
        /** Syntax that calls [subject] and that native search never reports, whatever its receiver. */
        fun unreported(subject: PsiNamedElement): List<ConventionSiteSyntax> =
            calls(subject) + listOfNotNull(subject.accessedComponent()?.let(::recordPattern))

        private fun recordPattern(component: PsiRecordComponent): ConventionSiteSyntax? =
            component.containingClass?.name?.let { RecordPattern(it, component.position()) }

        private fun calls(subject: PsiNamedElement): List<ConventionSiteSyntax> =
            when {
                subject !is KtNamedFunction && subject.calledJavaMethod() == null -> emptyList()
                subject.name == "equals" -> listOf(WhenEquality)
                subject.name == "iterator" -> listOf(JavaStatement("for", PsiForeachStatement::class.java))
                subject.name == "close" -> listOf(JavaStatement("try", PsiResourceListElement::class.java))
                else -> emptyList()
            }

        /** The syntax that can call a convention function named [name], or null for any other name. */
        fun forFunction(name: String): ConventionSiteSyntax? =
            when (name) {
                ConventionCallRole.GET.functionName -> IndexedRead
                ConventionCallRole.SET.functionName -> IndexedWrite
                ConventionCallRole.ITERATOR.functionName,
                ConventionCallRole.HAS_NEXT.functionName,
                ConventionCallRole.NEXT.functionName -> Loop
                ConventionCallRole.PROVIDE_DELEGATE.functionName,
                ConventionCallRole.GET_VALUE.functionName -> Delegate(writes = false)
                ConventionCallRole.SET_VALUE.functionName -> Delegate(writes = true)
                ConventionCallRole.INVOKE.functionName -> Invocation
                else ->
                    COMPONENT.matchEntire(name)?.let { Destructuring(it.groupValues[1].toInt() - 1) }
                        ?: OPERATOR_TOKENS[name]?.let(::Operation)
            }
    }
}

private val COMPONENT = Regex("component([1-9][0-9]*)")

/** The assignment that writes this indexed expression, through any parentheses. */
private fun KtExpression.writingOperation(): KtOperationReferenceExpression? {
    var current: PsiElement = this
    while (current.parent is KtParenthesizedExpression) current = current.parent
    return when (val parent = current.parent) {
        is KtBinaryExpression ->
            parent.operationReference.takeIf {
                parent.left === current && it.getReferencedNameElementType() in ASSIGNMENT_TOKENS
            }
        is KtUnaryExpression -> parent.operationReference.takeIf { it.getReferencedNameElementType() in STEP_TOKENS }
        else -> null
    }
}

/** The value that a write-back operator assigns. */
private fun KtOperationReferenceExpression.operand(): KtExpression? {
    val written =
        when (val parent = parent) {
            is KtBinaryExpression -> parent.left
            is KtUnaryExpression -> parent.baseExpression
            else -> null
        } ?: return null
    return KtPsiUtil.safeDeparenthesize(written)
}

private val STEP_TOKENS = setOf(KtTokens.PLUSPLUS, KtTokens.MINUSMINUS)

private val WRITE_BACK_TOKENS =
    setOf(KtTokens.PLUSEQ, KtTokens.MINUSEQ, KtTokens.MULTEQ, KtTokens.DIVEQ, KtTokens.PERCEQ) + STEP_TOKENS

private val ASSIGNMENT_TOKENS = WRITE_BACK_TOKENS + KtTokens.EQ

private fun tokens(vararg tokens: KtSingleValueToken): Map<IElementType, String> = tokens.associate { token ->
    token to token.value
}

/** Each operator function and the tokens that call it, a write-back form included. */
private val OPERATOR_TOKENS: Map<String, Map<IElementType, String>> =
    mapOf(
        "plus" to tokens(KtTokens.PLUS, KtTokens.PLUSEQ),
        "minus" to tokens(KtTokens.MINUS, KtTokens.MINUSEQ),
        "times" to tokens(KtTokens.MUL, KtTokens.MULTEQ),
        "div" to tokens(KtTokens.DIV, KtTokens.DIVEQ),
        "rem" to tokens(KtTokens.PERC, KtTokens.PERCEQ),
        "mod" to tokens(KtTokens.PERC, KtTokens.PERCEQ),
        "unaryPlus" to tokens(KtTokens.PLUS),
        "unaryMinus" to tokens(KtTokens.MINUS),
        "not" to tokens(KtTokens.EXCL),
        "inc" to tokens(KtTokens.PLUSPLUS),
        "dec" to tokens(KtTokens.MINUSMINUS),
        "plusAssign" to tokens(KtTokens.PLUSEQ),
        "minusAssign" to tokens(KtTokens.MINUSEQ),
        "timesAssign" to tokens(KtTokens.MULTEQ),
        "divAssign" to tokens(KtTokens.DIVEQ),
        "remAssign" to tokens(KtTokens.PERCEQ),
        "modAssign" to tokens(KtTokens.PERCEQ),
        "rangeTo" to tokens(KtTokens.RANGE),
        "rangeUntil" to tokens(KtTokens.RANGE_UNTIL),
        "contains" to tokens(KtTokens.IN_KEYWORD, KtTokens.NOT_IN),
        "compareTo" to tokens(KtTokens.LT, KtTokens.GT, KtTokens.LTEQ, KtTokens.GTEQ),
        "equals" to tokens(KtTokens.EQEQ, KtTokens.EXCLEQ),
    )

/**
 * Kast's own search for the convention sites of one subject, beside native reference search.
 *
 * [None] adds nothing. [All] joins several searches. [Inventory] reads every file of [Inventory.files] in the language
 * of its syntax, in path order. A file whose text does not spell the syntax is not parsed. Only an element that the
 * syntax admits, and that native search did not already deliver, enters the reference inventory. K2 work before
 * confirmation is only that of [Inventory.admits].
 */
internal sealed interface ConventionSiteSearch {
    fun observe(reference: PsiReference)

    fun forEachSite(
        admission: NativeRelationScopeAdmission,
        collector: IntellijRelationCollector,
        observation: IntellijReadObservation,
        process: (PsiReference) -> Boolean,
    ): Boolean

    data object None : ConventionSiteSearch {
        override fun observe(reference: PsiReference) = Unit

        override fun forEachSite(
            admission: NativeRelationScopeAdmission,
            collector: IntellijRelationCollector,
            observation: IntellijReadObservation,
            process: (PsiReference) -> Boolean,
        ) = true
    }

    class All(private val searches: List<ConventionSiteSearch>) : ConventionSiteSearch {
        override fun observe(reference: PsiReference) = searches.forEach { it.observe(reference) }

        override fun forEachSite(
            admission: NativeRelationScopeAdmission,
            collector: IntellijRelationCollector,
            observation: IntellijReadObservation,
            process: (PsiReference) -> Boolean,
        ): Boolean = searches.all { it.forEachSite(admission, collector, observation, process) }
    }

    /** [files] holds only the modules that can see the subject, so no other module is read. */
    class Inventory(
        private val project: Project,
        private val syntax: ConventionSiteSyntax,
        private val files: GlobalSearchScope,
        private val admits: (PsiElement) -> Boolean = { true },
    ) : ConventionSiteSearch {
        private val references = ConventionSiteReferences(syntax)

        override fun observe(reference: PsiReference) = references.observe(reference)

        override fun forEachSite(
            admission: NativeRelationScopeAdmission,
            collector: IntellijRelationCollector,
            observation: IntellijReadObservation,
            process: (PsiReference) -> Boolean,
        ): Boolean =
            try {
                val manager = PsiManager.getInstance(project)
                files.conventionFiles(syntax.fileType, admission, observation).all { file ->
                    admission.check()
                    val psi = observation.call(IntellijReadCall.PSI_FIND_FILE) { manager.findFile(file) }
                    when {
                        psi == null -> collector.blockPartition(RelationLimitation.PROVIDER_INCOMPLETE)
                        !spells(psi.viewProvider.contents) -> true
                        else ->
                            psi.conventionSites(admission, syntax::admits).filter(admits).all {
                                references.process(it, collector, process)
                            }
                    }
                }
            } catch (_: NativeRelationScopeStopped) {
                false
            }

        /** Reads [sites] in place of every file. */
        fun offer(
            sites: List<PsiElement>,
            collector: IntellijRelationCollector,
            process: (PsiReference) -> Boolean,
        ): Boolean =
            sites
                .filter { site -> site.containingFile.virtualFile?.let(files::contains) == true && admits(site) }
                .all { references.process(it, collector, process) }

        private fun spells(text: CharSequence): Boolean =
            syntax.spellings.isEmpty() || syntax.spellings.any { text.contains(it) }
    }
}

/** The files of one language in this scope, in path order. */
internal fun GlobalSearchScope.conventionFiles(
    type: FileType,
    admission: NativeRelationScopeAdmission,
    observation: IntellijReadObservation,
): List<VirtualFile> {
    val found = mutableListOf<VirtualFile>()
    val _ =
        observation.search(IntellijReadSearch.SCOPED_FILES) { search ->
            FileTypeIndex.processFiles(
                type,
                { file ->
                    search.callbackEntered()
                    admission.check()
                    found += file
                    true
                },
                admission.wrap(this),
            )
        }
    return found.sortedBy(VirtualFile::getPath)
}

/** Each element of this file that [admits] accepts, in source order. */
internal fun PsiFile.conventionSites(
    admission: NativeRelationScopeAdmission,
    admits: (PsiElement) -> Boolean,
): List<PsiElement> {
    val sites = mutableListOf<PsiElement>()
    PsiTreeUtil.processElements(this) { element ->
        ProgressManager.checkCanceled()
        admission.check()
        if (admits(element)) sites += element
        true
    }
    return sites
}

/** The references of the sites of [syntax] that native search did not deliver. */
internal class ConventionSiteReferences(private val syntax: ConventionSiteSyntax) {
    private val delivered = hashSetOf<SiteKey>()

    fun observe(reference: PsiReference) {
        delivered += SiteKey(reference)
    }

    /** A site without a reference cannot be confirmed, so the inventory stops short of a proof. */
    fun process(
        site: PsiElement,
        collector: IntellijRelationCollector,
        process: (PsiReference) -> Boolean,
    ): Boolean {
        val references = syntax.references(site)
        if (references.isEmpty()) return collector.blockPartition(RelationLimitation.PROVIDER_INCOMPLETE)
        return references.all { reference -> SiteKey(reference) in delivered || process(reference) }
    }
}

/** One reference at one site. Native search and the inventory deliver equal keys for the same reference. */
private data class SiteKey(val element: PsiElement, val kind: Class<*>, val range: TextRange) {
    constructor(reference: PsiReference) : this(reference.element, reference.javaClass, reference.rangeInElement)
}
