package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CompilerSignatureDocument
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument.FunctionValue
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument.InvokedByCallee
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument.InvokedInPlace
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument.Unproven
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import kotlinx.coroutines.runBlocking

/**
 * A constructor reference `::Type` is a callable reference to the constructor that the compiler resolves. A callers
 * read of the class, or of that constructor, credits it as a call where the compiler inlines it, and lists it with the
 * reason of its completion proof everywhere else. The compiler's resolved constructor, never a name, decides which
 * subject the reference belongs to: a typealias, a nested or inner class and a Java class all resolve to a constructor.
 */
internal class NativeConstructorReferenceTest : NativeCallableReferenceFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testAnInlinedConstructorReferenceIsACallerOfItsClass(): Unit = runBlocking {
        assertCredited("fun caller(xs: List<Int>) = xs.map(::Widget)", primary, ofClass)
    }

    fun testAnInlinedConstructorReferenceIsACallerOfItsConstructor(): Unit = runBlocking {
        assertCredited("fun caller(xs: List<Int>) = xs.map(::Widget)", primary, ofConstructor)
    }

    fun testAStoredConstructorReferenceIsListedForItsClass(): Unit = runBlocking {
        assertUncredited(
            fixture = prepare(caller(stored), primary),
            unproven = true,
            reason = Unproven::class,
            query = ofClass,
        )
    }

    fun testAStoredConstructorReferenceIsListedForItsConstructor(): Unit = runBlocking {
        assertUncredited(
            fixture = prepare(caller(stored), primary),
            unproven = true,
            reason = Unproven::class,
            query = ofConstructor,
        )
    }

    fun testAReturnedConstructorReferenceIsListedForItsClass(): Unit = runBlocking {
        assertUncredited(
            fixture = prepare(caller(returned), primary),
            unproven = false,
            reason = FunctionValue::class,
            query = ofClass,
        )
    }

    fun testAReturnedConstructorReferenceIsListedForItsConstructor(): Unit = runBlocking {
        assertUncredited(
            fixture = prepare(caller(returned), primary),
            unproven = false,
            reason = FunctionValue::class,
            query = ofConstructor,
        )
    }

    fun testAConstructorReferenceThatANonInlineCalleeRunsIsListed(): Unit = runBlocking {
        val source = "fun make(block: (Int) -> Widget) = block(1)\nfun caller() = make(::Widget)"
        assertUncredited(
            fixture = prepare(caller(source), primary),
            unproven = false,
            reason = InvokedByCallee::class,
            query = ofClass,
        )
    }

    fun testAConstructorReferenceToANoinlineParameterIsListed(): Unit = runBlocking {
        val source =
            "val registry = mutableListOf<(Int) -> Widget>()\n" +
                "inline fun make(noinline block: (Int) -> Widget) { registry += block }\n" +
                "fun caller() = make(::Widget)"
        assertUncredited(
            fixture = prepare(caller(source), primary),
            unproven = true,
            reason = Unproven::class,
            query = ofClass,
        )
    }

    fun testAConstructorReferenceToACrossinlineParameterIsListed(): Unit = runBlocking {
        val source =
            "val registry = mutableListOf<() -> Widget>()\n" +
                "inline fun make(crossinline block: (Int) -> Widget) { registry += { block(1) } }\n" +
                "fun caller() = make(::Widget)"
        assertUncredited(
            fixture = prepare(caller(source), primary),
            unproven = true,
            reason = Unproven::class,
            query = ofClass,
        )
    }

    fun testAConstructorReferenceInvokedInPlaceIsListed(): Unit = runBlocking {
        val fixture = prepare(caller("fun caller() = (::Widget)(1)"), primary)
        assertUncredited(fixture = fixture, unproven = false, reason = InvokedInPlace::class, query = ofClass)
    }

    /** The expected type selects the `String` constructor; the class read covers it, as it covers every constructor. */
    fun testASecondaryConstructorReferenceIsListedForItsClass(): Unit = runBlocking {
        val fixture = prepare(caller("fun caller(): (String) -> Widget = ::Widget"), secondary)
        assertUncredited(fixture = fixture, unproven = false, reason = FunctionValue::class, query = ofClass)
    }

    /** Each constructor is its own subject: only the `String` constructor lists the reference. */
    fun testASecondaryConstructorReferenceIsListedOnceForItsConstructors(): Unit = runBlocking {
        val fixture = prepare(caller("fun caller(): (String) -> Widget = ::Widget"), secondary)
        assertUncredited(fixture = fixture, unproven = false, reason = FunctionValue::class, query = ofConstructor)
    }

    fun testAnInlinedSecondaryConstructorReferenceIsACallerOfItsConstructor(): Unit = runBlocking {
        assertCredited("fun caller(xs: List<String>) = xs.map(::Widget)", secondary, ofConstructor)
    }

    fun testATypealiasConstructorReferenceIsACallerOfItsClass(): Unit = runBlocking {
        assertCredited("fun caller(xs: List<Int>) = xs.map(::Alias)", aliased, ofClass)
    }

    fun testATypealiasConstructorReferenceIsListedForItsClass(): Unit = runBlocking {
        val fixture = prepare(caller("fun caller(): (Int) -> Widget = ::Alias"), aliased)
        assertUncredited(fixture = fixture, unproven = false, reason = FunctionValue::class, query = ofClass)
    }

    fun testATypealiasConstructorReferenceIsACallerOfItsConstructor(): Unit = runBlocking {
        assertCredited("fun caller(xs: List<Int>) = xs.map(::Alias)", aliased, ofConstructor)
    }

    fun testATypealiasConstructorReferenceIsListedForItsConstructor(): Unit = runBlocking {
        val fixture = prepare(caller("fun caller(): (Int) -> Widget = ::Alias"), aliased)
        assertUncredited(fixture = fixture, unproven = false, reason = FunctionValue::class, query = ofConstructor)
    }

    /** A call through an alias of an alias constructs the class, as the class name does. */
    fun testACallThroughATypealiasChainIsACallerOfItsClass(): Unit = runBlocking {
        val targets = aliased.first to aliased.second + "typealias Renamed = Alias\n"
        val fixture = prepare(caller("fun caller() = Renamed(1)"), targets)
        val outcome =
            fixture
                .protocol()
                .execute(
                    request = ofClass,
                    lease = fixture.lease,
                    budget = NativeDeclaredEffectQuery.budget,
                    policy = NativeDeclaredEffectQuery.policy,
                )
        assertTrue("Expected a complete answer, received $outcome", outcome is OperationOutcome.Complete)
        val row = (outcome as OperationOutcome.Complete).evidence.payload.items.values.single()
        val signature = (row as QueryResultItemDocument.ExactSymbol).signature as CompilerSignatureDocument.Function
        assertEquals("consumer.caller", signature.qualifiedIdentity.value)
    }

    fun testANestedClassConstructorReferenceIsACallerOfItsClass(): Unit = runBlocking {
        assertCredited("fun caller(xs: List<Int>) = xs.map(Outer::Nested)", nested, ofNested)
    }

    fun testANestedClassConstructorReferenceIsListedForItsClass(): Unit = runBlocking {
        val fixture = prepare(caller("fun caller(): (Int) -> Outer.Nested = Outer::Nested"), nested)
        assertUncredited(fixture = fixture, unproven = false, reason = FunctionValue::class, query = ofNested)
    }

    fun testAnInnerClassConstructorReferenceIsACallerOfItsClass(): Unit = runBlocking {
        assertCredited("fun caller(o: Outer, xs: List<Int>) = xs.map(o::Inner)", inner, ofInner)
    }

    fun testAnInnerClassConstructorReferenceIsListedForItsClass(): Unit = runBlocking {
        val fixture = prepare(caller("fun caller(o: Outer): (Int) -> Outer.Inner = o::Inner"), inner)
        assertUncredited(fixture = fixture, unproven = false, reason = FunctionValue::class, query = ofInner)
    }

    fun testAJavaConstructorReferenceIsACallerOfItsClass(): Unit = runBlocking {
        assertCredited("fun caller(xs: List<Int>) = xs.map(::JavaType)", java, ofJava)
    }

    fun testAJavaConstructorReferenceIsListedForItsClass(): Unit = runBlocking {
        val fixture = prepare(caller("fun caller(): (Int) -> JavaType = ::JavaType"), java)
        assertUncredited(fixture = fixture, unproven = false, reason = FunctionValue::class, query = ofJava)
    }

    fun testAnInlinedImplicitConstructorReferenceIsACallerOfItsClass(): Unit = runBlocking {
        assertCredited("fun caller() = run(::Plain)", implicit, ofPlain)
    }

    /**
     * A class without a declared constructor has an implicit one, which has no declaration of its own to name as the
     * referenced callable. Its value stays unproven and listed; it is never hidden.
     */
    fun testAnImplicitConstructorReferenceStaysUnproven(): Unit = runBlocking {
        val fixture = prepare(caller("fun caller(): () -> Plain = ::Plain"), implicit)
        assertUncredited(fixture = fixture, unproven = true, reason = Unproven::class, query = ofPlain)
    }

    fun testAJavaDefaultConstructorReferenceStaysUnproven(): Unit = runBlocking {
        val fixture =
            prepare(
                caller("fun caller(): () -> Bare = ::Bare"),
                "Bare.java" to "package proof;\npublic class Bare {}\n",
            )
        assertUncredited(
            fixture = fixture,
            unproven = true,
            reason = Unproven::class,
            query = request(name = "Bare", kind = QueryDeclarationKindDocument.CLASS),
        )
    }

    fun testAConstructorReferenceInATopLevelPropertyKeepsTheAnswerIncomplete(): Unit = runBlocking {
        assertOmitted("val reference = ::Widget", primary, ofClass)
    }

    fun testAConstructorReferenceInATopLevelPropertyKeepsItsConstructorIncomplete(): Unit = runBlocking {
        assertOmitted("val reference = ::Widget", primary, ofConstructor)
    }

    fun testAnImplicitConstructorReferenceInATopLevelPropertyKeepsTheAnswerIncomplete(): Unit = runBlocking {
        assertOmitted("val reference = ::Plain", implicit, ofPlain)
    }

    private val stored = "val registry = mutableListOf<(Int) -> Widget>()\nfun caller() { registry += ::Widget }"
    private val returned = "fun caller(): (Int) -> Widget = ::Widget"

    private val primary = "Targets.kt" to "package proof\nclass Widget(val value: Int)\n"
    private val secondary =
        "Targets.kt" to "package proof\nclass Widget {\n    constructor(value: Int)\n    constructor(text: String)\n}\n"
    private val aliased = "Targets.kt" to "package proof\nclass Widget(val value: Int)\ntypealias Alias = Widget\n"
    private val nested = "Targets.kt" to "package proof\nclass Outer {\n    class Nested(val value: Int)\n}\n"
    private val inner = "Targets.kt" to "package proof\nclass Outer {\n    inner class Inner(val value: Int)\n}\n"
    private val java =
        "JavaType.java" to "package proof;\npublic class JavaType {\n    public JavaType(int value) {}\n}\n"

    private val implicit = "Targets.kt" to "package proof\nclass Plain\n"
    private val ofPlain = request(name = "Plain", kind = QueryDeclarationKindDocument.CLASS)
    private val ofClass = request(name = "Widget", kind = QueryDeclarationKindDocument.CLASS)
    /** A constructor is selected from every declaration in scope; only `proof.Widget` declares constructors. */
    private val ofConstructor =
        request(kind = QueryDeclarationKindDocument.CONSTRUCTOR).let { query ->
            query.copy(from = (query.from as QueryFromDocument.Symbols).copy(match = QueryMatchDocument.All))
        }
    private val ofNested = request(name = "Nested", kind = QueryDeclarationKindDocument.CLASS)
    private val ofInner = request(name = "Inner", kind = QueryDeclarationKindDocument.CLASS)
    private val ofJava = request(name = "JavaType", kind = QueryDeclarationKindDocument.CLASS)
}
