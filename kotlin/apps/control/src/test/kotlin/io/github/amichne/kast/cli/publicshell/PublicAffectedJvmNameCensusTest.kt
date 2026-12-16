package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.publicshell.AffectedCensusTrait.JVM_NAME
import io.github.amichne.kast.cli.publicshell.AffectedKind.FUNCTION
import io.github.amichne.kast.cli.publicshell.AffectedKind.PROPERTY
import io.github.amichne.kast.cli.publicshell.AffectedKind.TYPE_ALIAS
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The `JvmName` annotations that qualify a Kotlin declaration, in each form that names `JvmName`. */
class PublicAffectedJvmNameCensusTest {
    /** Each declaration as name, kind, whether it is local, and its traits. */
    private fun census(text: String) =
        affectedCensus(text, AffectedLanguage.KOTLIN).declarations.map { listOf(it.name, it.kind, it.local, it.traits) }

    private fun member(name: String, kind: AffectedKind, vararg traits: AffectedCensusTrait) =
        listOf(name, kind, false, traits.toSet())

    @Test
    fun `a JvmName through an import alias or a type alias qualifies only the declaration it annotates`() {
        val text =
            """
            import kotlin.jvm.JvmName as Renamed
            typealias Named = kotlin.jvm.JvmName
            typealias Chained = Renamed
            fun first() = 1
            @Renamed("a") fun imported() = 1
            @Named("b") fun aliased() = 1
            @Chained("c") fun chained() = 1
            val gone: Int
                @Renamed("d") get() = 1
            @Other("e") fun kept() = 1
            """
                .trimIndent()

        assertEquals(
            listOf(
                member("Named", TYPE_ALIAS),
                member("Chained", TYPE_ALIAS),
                member("first", FUNCTION),
                member("imported", FUNCTION, JVM_NAME),
                member("aliased", FUNCTION, JVM_NAME),
                member("chained", FUNCTION, JVM_NAME),
                member("gone", PROPERTY, JVM_NAME),
                member("kept", FUNCTION),
            ),
            census(text),
        )
    }

    @Test
    fun `a JvmName on an accessor qualifies its property`() {
        val text =
            """
            val gone: Int
                @JvmName("renamed") get() = 1
            var both: Int = 0
                @JvmName("setIt") private set
            val plain: Int get() = 2
            """
                .trimIndent()

        assertEquals(
            listOf(member("gone", PROPERTY, JVM_NAME), member("both", PROPERTY, JVM_NAME), member("plain", PROPERTY)),
            census(text),
        )
    }
}
