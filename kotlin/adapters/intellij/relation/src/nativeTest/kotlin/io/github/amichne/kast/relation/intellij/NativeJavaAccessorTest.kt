package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiMethod
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationIncompleteCoverage
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationRequest
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtProperty

/**
 * Kotlin property syntax calls Java accessors without naming them. K2 resolves each such name to the Java property and
 * fixes which accessors the site calls, so incoming reads of an accessor list the property uses that call it.
 */
class NativeJavaAccessorTest : NativeConventionFixture() {
    override val fixtureSdkName = "java-accessor-jdk"

    fun testPropertySyntaxCalleesIncludeTheSelectedAccessors() {
        val fixture = accessorFixture()
        val actual = EXPECTED_CALLEES.keys.associateWith { rows(fixture.relation(it, RelationMeaning.Callees)) }
        assertEquals(EXPECTED_CALLEES.mapValues { (_, callees) -> Rows.Complete(callees.sorted()) }, actual)
    }

    /**
     * A read calls the getter and a plain assignment the setter. A compound assignment or an increment calls both, and
     * `plusAssign` changes the value that the getter returned, so it calls the getter only.
     */
    fun testIncomingReadsListEachPropertyUseUnderItsAccessor() {
        val fixture = accessorFixture()
        val actual =
            INCOMING.flatMap { meaning ->
                    EXPECTED_INCOMING.keys.map { (it to meaning) to rows(fixture.relation(meaning) { javaMethod(it) }) }
                }
                .toMap()
        val expected = actual.mapValues { (key, _) ->
            val (accessor, meaning) = key
            val references = if (meaning == RelationMeaning.References) EXTRA_REFERENCES[accessor] else null
            Rows.Complete((EXPECTED_INCOMING.getValue(accessor) + references.orEmpty()).sorted())
        }
        assertEquals(expected, actual)
    }

    /** A Kotlin override of a Java getter or setter keeps the Java property, so its property uses call it. */
    fun testIncomingReadsOfAKotlinOverrideListItsPropertyUses() {
        val fixture = accessorFixture()
        val actual =
            INCOMING.flatMap { meaning ->
                    OVERRIDE_USES.keys.map { (it to meaning) to rows(fixture.relation(it, meaning)) }
                }
                .toMap()
        assertEquals(actual.mapValues { (key, _) -> Rows.Complete(OVERRIDE_USES.getValue(key.first)) }, actual)
    }

    /**
     * An unrelated Kotlin declaration with the property's name, and a use that calls only the other accessor, leave the
     * result complete. The property name, the parameter list, and the static modifier each prove that no use exists.
     */
    fun testAccessorsWithoutPropertyUsesStayComplete() {
        val fixture = accessorFixture()
        val expected =
            mapOf(
                "getUnread" to listOf("callsUnread"),
                "getKeyed" to listOf("callsKeyed"),
                "getShared" to listOf("callsShared"),
                "setLedger" to emptyList(),
            )
        val actual = INCOMING.flatMap { meaning ->
            expected.keys.map { (it to meaning) to rows(fixture.relation(meaning) { javaMethod(it) }) }
        }
        assertEquals(actual.map { (key, _) -> key to Rows.Complete(expected.getValue(key.first)) }, actual)
    }

    /** A name that K2 cannot resolve may call the accessor, so it qualifies the read as an unresolved target. */
    fun testAnUnresolvedPropertyNameStaysUnproven() {
        val fixture = accessorFixture(KOTLIN + "\nfun readsUnknown(value: Unknown) = value.total\n")
        val actual = INCOMING.associateWith { meaning ->
            when (val read = fixture.relation(meaning) { javaMethod("getTotal") }) {
                is RelationCompilation.Qualified -> read.coverage.limitations
                is RelationCompilation.Complete,
                is RelationCompilation.Rejected -> error("Expected a qualified read, received $read")
            }
        }
        assertEquals(INCOMING.associateWith { setOf(RelationLimitation.UNRESOLVED_TARGET) }, actual)
        // Another property name stays complete.
        assertEquals(
            Rows.Complete(EXPECTED_INCOMING.getValue("getLabel")),
            rows(fixture.relation(RelationMeaning.Callers) { javaMethod("getLabel") }),
        )
    }

    /** The word index offers several files at once; every property use in every file still reaches the inventory. */
    fun testPropertyUsesInManyFilesAreAllListed() {
        val fixture = accessorFixture()
        val spread = (1..SPREAD_FILES).map { "readsLabelIn$it" }
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                val directory = fixture.callerFile.parent
                for (name in spread) {
                    val text = "package consumer\nfun $name(bean: Bean) = bean.label\n"
                    directory.createChildData(this, "$name.kt").setBinaryContent(text.toByteArray())
                }
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        val expected = (EXPECTED_INCOMING.getValue("getLabel") + spread).sorted()
        repeat(SPREAD_READS) { _ ->
            assertEquals(expected, drain(fixture, fixture.relation(RelationMeaning.Callers) { javaMethod("getLabel") }))
        }
    }

    /** Follows each continuation to the last page; a page limit is not an omission. */
    private fun drain(fixture: NativeReferenceFixture, first: RelationCompilation): List<String> {
        val names = mutableListOf<String>()
        var read = first
        repeat(SPREAD_FILES) { _ ->
            when (val page = read) {
                is RelationCompilation.Complete ->
                    return (names + page.batch.facts.map { it.source.name.value }).sorted()
                is RelationCompilation.Qualified -> {
                    val coverage = page.coverage
                    assertTrue(
                        "only the page limit may stop a read: $page",
                        coverage is RelationIncompleteCoverage.Resumable,
                    )
                    names += page.batch.facts.map { it.source.name.value }
                    val request =
                        RelationRequest.resume(
                                subject = page.batch.request.subject as RelationEndpoint.Resolved,
                                meaning = page.batch.request.meaning,
                                budget = page.batch.request.budget,
                                continuation = (coverage as RelationIncompleteCoverage.Resumable).continuation,
                            )
                            .nativeRefined()
                    read = runBlocking {
                        IntellijRelationCompilerQuery()
                            .read(
                                project = project,
                                currentLease = request.subject.lease,
                                request = request,
                                modelCompilation = fixture.model,
                            )
                    }
                }
                is RelationCompilation.Rejected -> fail("the read was rejected: ${page.reason}")
            }
        }
        error("the pages did not end")
    }

    /** The query engine walks and traces callers hop by hop, so each hop past a property use must stay complete. */
    fun testCallerHopsContinueThroughPropertyUses() {
        val fixture = accessorFixture()
        val walked = mutableListOf<String>()
        var frontier = rows(fixture.relation(RelationMeaning.Callers) { javaMethod("getLabel") })
        while (frontier is Rows.Complete && frontier.names.isNotEmpty()) {
            walked += frontier.names
            val next = frontier.names.map { rows(fixture.relation(it, RelationMeaning.Callers)) }
            frontier =
                next.firstOrNull { it is Rows.Incomplete }
                    ?: Rows.Complete(next.flatMap { (it as Rows.Complete).names })
        }
        assertEquals(Rows.Complete(emptyList()), frontier)
        assertEquals(
            listOf("callsMethods", "readsImplicitly", "readsLabel", "readsSafely", "relaysLabel", "relaysTwice"),
            walked.sorted(),
        )
    }

    /** Java calls a Kotlin property through its accessors, and the property's own search keeps those callers. */
    fun testJavaCallsToAKotlinPropertyStayItsCallers() {
        val fixture = accessorFixture()
        val actual = INCOMING.associateWith { meaning ->
            rows(
                fixture.relation(meaning) {
                    val file = psiManager.findFile(fixture.callerFile) as KtFile
                    PsiTreeUtil.collectElementsOfType(file, KtProperty::class.java).single { it.name == "level" }
                }
            )
        }
        assertEquals(INCOMING.associateWith { Rows.Complete(listOf("level", "raise")) }, actual)
    }

    /** A Kotlin function that overrides nothing from Java is not a Java property accessor. */
    fun testAKotlinFunctionWithAnAccessorNameStaysComplete() {
        val fixture = accessorFixture()
        for (meaning in INCOMING) {
            assertEquals(Rows.Complete(listOf("callsPlain")), rows(fixture.relation("Plain.getLabel", meaning)))
        }
    }

    /** The callee of a call has its own item, so an invoked property value qualifies the read there. */
    fun testAnInvokedPropertyValueFailsClosed() {
        assertEquals(Rows.Incomplete, rows(accessorFixture().relation("invokesProperty", RelationMeaning.Callees)))
    }

    /** A callable reference calls nothing. It stays a retained callable for the callback proof. */
    fun testAPropertyReferenceIsARetainedCallable() {
        val batch = accessorFixture().complete("refersToProperty", RelationMeaning.Callees)
        assertEquals(0, batch.facts.size)
        assertEquals(1, batch.callableObservations.size)
    }

    /** The resolved role proves that the empty callees of `readsPlatform` come from a compiled accessor. */
    fun testACompiledAccessorIsOutsideTheSourceDomain() {
        val fixture = accessorFixture()
        val selected =
            ApplicationManager.getApplication().runReadAction<Pair<List<ConventionCallRole>, ConventionCallTarget>> {
                val projection = defaultLimitProjection(project, fixture.request.subject.lease.workspaceRoot)
                val file = checkNotNull(psiManager.findFile(fixture.callerFile))
                val site =
                    PsiTreeUtil.findElementOfClassAtOffset(
                        file,
                        KOTLIN.indexOf("thread.name") + "thread.".length,
                        KtNameReferenceExpression::class.java,
                        false,
                    )
                val roles = projection.propertyRoles(checkNotNull(site))
                roles to projection.resolveConvention(site.mainReference, roles.single())
            }
        assertEquals(listOf(ConventionCallRole.JAVA_GETTER) to ConventionCallTarget.Binary, selected)
        assertEquals(0, fixture.complete("readsPlatform", RelationMeaning.Callees).scopeExclusions.size)
    }

    /** One name per fact, so a site listed twice or under the wrong accessor changes the rows. */
    private sealed interface Rows {
        data class Complete(val names: List<String>) : Rows

        data object Incomplete : Rows
    }

    private fun rows(read: RelationCompilation): Rows =
        when (read) {
            is RelationCompilation.Complete -> {
                val callees = read.batch.request.meaning == RelationMeaning.Callees
                Rows.Complete(
                    read.batch.facts.map { if (callees) it.target.name.value else it.source.name.value }.sorted()
                )
            }
            is RelationCompilation.Qualified -> Rows.Incomplete
            is RelationCompilation.Rejected -> error("Accessor read returned ${read.reason}")
        }

    private fun accessorFixture(kotlin: String = KOTLIN): NativeReferenceFixture {
        val fixture = conventionFixture(kotlin)
        ApplicationManager.getApplication().invokeAndWait {
            WriteCommandAction.runWriteCommandAction(project) {
                val directory = fixture.callerFile.parent.createChildDirectory(this, "consumer")
                directory.createChildData(this, "Bean.java").setBinaryContent(JAVA.toByteArray())
                directory.createChildData(this, "Reader.java").setBinaryContent(JAVA_READER.toByteArray())
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
        return fixture
    }

    private fun javaMethod(name: String): PsiMethod {
        val file = checkNotNull(getOrCreateProjectBaseDir().findFileByRelativePath("src/consumer/Bean.java"))
        val bean: PsiClass = (psiManager.findFile(file) as PsiJavaFile).classes.single()
        return bean.findMethodsByName(name, false).single()
    }
}

private val INCOMING = listOf(RelationMeaning.Callers, RelationMeaning.References)

private const val SPREAD_FILES = 48

private const val SPREAD_READS = 5

/** Callers and references of each Java accessor, by the declaration that holds the use. */
private val EXPECTED_INCOMING: Map<String, List<String>> =
    mapOf(
        "getLabel" to listOf("callsMethods", "readsImplicitly", "readsLabel", "readsSafely"),
        "setLabel" to listOf("callsMethods", "writesLabel", "writesParenthesized"),
        "isArchived" to listOf("readsArchived"),
        "setArchived" to listOf("writesArchived"),
        "getTotal" to listOf("bumpsTotal", "incrementsTotal"),
        "setTotal" to listOf("bumpsTotal", "incrementsTotal"),
        "getLedger" to listOf("addsToLedger"),
        // The value that the getter returns is invoked, so the getter runs.
        "getAdder" to listOf("invokesProperty"),
    )

/** A property reference names the getter without calling it. */
private val EXTRA_REFERENCES: Map<String, List<String>> = mapOf("getLabel" to listOf("refersToProperty"))

private val OVERRIDE_USES: Map<String, List<String>> =
    mapOf("Sub.getLabel" to listOf("readsOverride"), "Sub.setLabel" to listOf("writesOverride"))

private val EXPECTED_CALLEES: Map<String, Set<String>> =
    mapOf(
        "readsLabel" to setOf("getLabel"),
        "readsSafely" to setOf("getLabel"),
        "readsImplicitly" to setOf("getLabel"),
        "readsOverride" to setOf("getLabel"),
        "readsArchived" to setOf("isArchived"),
        "writesLabel" to setOf("setLabel"),
        "writesArchived" to setOf("setArchived"),
        "writesParenthesized" to setOf("setLabel"),
        "writesOverride" to setOf("setLabel"),
        "bumpsTotal" to setOf("getTotal", "setTotal"),
        "incrementsTotal" to setOf("getTotal", "setTotal"),
        // The operator mutates the value that the getter returned, so no setter runs.
        "addsToLedger" to setOf("getLedger", "plusAssign"),
        "callsMethods" to setOf("getLabel", "setLabel"),
        "readsComponent" to setOf("component"),
        // A compiled accessor is outside a source domain, as a binary operator is.
        "readsPlatform" to emptySet(),
        // A Kotlin property and a Java field run no Java accessor.
        "readsKotlin" to emptySet(),
        "readsField" to emptySet(),
        "readsOther" to emptySet(),
    )

private val JAVA =
    """
    package consumer;
    public class Bean {
        public int field;
        public String getLabel() { return ""; }
        public void setLabel(String label) {}
        public boolean isArchived() { return false; }
        public void setArchived(boolean archived) {}
        public int getTotal() { return 0; }
        public void setTotal(int total) {}
        public Ledger getLedger() { return null; }
        public void setLedger(Ledger ledger) {}
        public String getUnread() { return ""; }
        public String getKeyed(String key) { return key; }
        public static String getShared() { return ""; }
        public Adder getAdder() { return null; }
        public record Pair(int component) {}
    }
    """
        .trimIndent()

private val KOTLIN =
    """
    package consumer
    class Ledger { operator fun plusAssign(amount: Int) {} }
    class Sub : Bean() {
        override fun getLabel(): String = "sub"
        override fun setLabel(label: String) {}
    }
    class Plain(val keyed: Int, val shared: Int) { fun getLabel() = keyed }
    fun readsLabel(bean: Bean) = bean.label
    fun readsSafely(bean: Bean?) = bean?.label
    fun Bean.readsImplicitly() = label
    fun readsOverride(sub: Sub) = sub.label
    fun writesOverride(sub: Sub) { sub.label = "y" }
    fun readsArchived(bean: Bean) = bean.isArchived
    fun writesLabel(bean: Bean) { bean.label = "x" }
    fun writesArchived(bean: Bean) { bean.isArchived = true }
    fun writesParenthesized(bean: Bean) { (bean.label) = "x" }
    fun bumpsTotal(bean: Bean) { bean.total += 1 }
    fun incrementsTotal(bean: Bean) { bean.total++ }
    fun addsToLedger(bean: Bean) { bean.ledger += 1 }
    fun callsMethods(bean: Bean) { bean.getLabel(); bean.setLabel("x") }
    fun callsUnread(bean: Bean) = bean.getUnread()
    fun callsKeyed(bean: Bean) = bean.getKeyed("a")
    fun callsShared() = Bean.getShared()
    fun callsPlain(plain: Plain) = plain.getLabel()
    class Adder { operator fun invoke(amount: Int) = amount }
    fun invokesProperty(bean: Bean) = bean.adder(1)
    fun refersToProperty(bean: Bean) = bean::label
    fun readsComponent(pair: Bean.Pair) = pair.component
    fun readsPlatform(thread: Thread) = thread.name
    fun readsKotlin(plain: Plain) = plain.keyed
    fun readsField(bean: Bean) = bean.field
    class Other { val unread = 1 }
    fun readsOther(other: Other) = other.unread
    fun relaysLabel(bean: Bean) = readsLabel(bean)
    fun relaysTwice(bean: Bean) = relaysLabel(bean)
    class Holder { var level: Int = 0 }
    """
        .trimIndent()

private val JAVA_READER =
    """
    package consumer;
    public class Reader {
        public int level(Holder holder) { return holder.getLevel(); }
        public void raise(Holder holder) { holder.setLevel(1); }
    }
    """
        .trimIndent()
