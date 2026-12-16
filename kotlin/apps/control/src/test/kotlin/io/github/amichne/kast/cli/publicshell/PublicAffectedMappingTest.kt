package io.github.amichne.kast.cli.publicshell

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PublicAffectedMappingTest {
    private fun lines(text: String): SitesSourceLines =
        SitesSourceLines.of(text.toByteArray(Charsets.UTF_8)) ?: throw AssertionError("unplaced fixture")

    /** The declaration whose source is the first occurrence of [declaration] in [text]. */
    private fun declared(text: String, kind: AffectedKind, declaration: String, name: String): AffectedDeclaration {
        val start = text.indexOf(declaration)
        check(start >= 0) { declaration }
        return AffectedDeclaration("exact:v5:$name", kind, start, start + declaration.length, name)
    }

    private fun changed(first: Int, last: Int = first) = AffectedRange("a.kt", first, last, AffectedHunk.CHANGED)

    private fun inserted(first: Int, last: Int = first) = AffectedRange("a.kt", first, last, AffectedHunk.INSERTED)

    private fun mapped(mapping: AffectedMapping?): List<Triple<String, Int, Int>> =
        checkNotNull(mapping).mapped.map { Triple(it.declaration.name, it.first, it.last) }

    @Test
    fun `a changed line maps to the smallest declaration that holds it`() {
        val text = "class C {\n    fun a() {\n        call()\n    }\n}\nfun b() = 1\n"
        val declarations =
            listOf(
                declared(text, AffectedKind.CLASSLIKE, text.substringBefore("\nfun b"), "C"),
                declared(text, AffectedKind.FUNCTION, "fun a() {\n        call()\n    }", "a"),
                declared(text, AffectedKind.FUNCTION, "fun b() = 1", "b"),
            )

        val mapping = mapAffectedDeclarations(declarations, lines(text), listOf(changed(3), changed(6)))

        assertEquals(listOf(Triple("a", 2, 4), Triple("b", 6, 6)), mapped(mapping))
        assertEquals(emptyList<Int>(), checkNotNull(mapping).unmapped)
    }

    @Test
    fun `a new constructor property also maps to its constructor`() {
        val text = "class P(\n    val a: Int,\n    val b: Boolean = false,\n)\n"
        val declarations =
            listOf(
                declared(text, AffectedKind.CLASSLIKE, text.dropLast(1), "P"),
                declared(text, AffectedKind.CONSTRUCTOR, text.substring(text.indexOf("("), text.length - 1), "P"),
                declared(text, AffectedKind.PROPERTY, "val a: Int", "a"),
                declared(text, AffectedKind.PROPERTY, "val b: Boolean = false", "b"),
            )

        val mapping = mapAffectedDeclarations(declarations, lines(text), listOf(inserted(3)))

        assertEquals(listOf(Triple("b", 3, 3), Triple("P", 1, 4)), mapped(mapping))
        assertEquals(AffectedKind.CONSTRUCTOR, checkNotNull(mapping).mapped.last().declaration.kind)
    }

    @Test
    fun `an inserted blank line maps to nothing and counts as no unmapped line`() {
        val text = "class C {\n    fun f() = 1\n\n    fun g() = 2\n}\n"
        val declarations =
            listOf(
                declared(text, AffectedKind.CLASSLIKE, text.dropLast(1), "C"),
                declared(text, AffectedKind.FUNCTION, "fun f() = 1", "f"),
                declared(text, AffectedKind.FUNCTION, "fun g() = 2", "g"),
            )

        val mapping = mapAffectedDeclarations(declarations, lines(text), listOf(inserted(3, 4)))

        assertEquals(listOf(Triple("g", 4, 4)), mapped(mapping))
        assertEquals(emptyList<Int>(), checkNotNull(mapping).unmapped)
    }

    @Test
    fun `a line made blank and a blank line inserted beside a raw string still map`() {
        val blanked = "class C {\n\n}\n"
        val raw = "class C {\n\n    val s = \"\"\"a\"\"\"\n}\n"
        for ((text, range) in listOf(blanked to changed(2), raw to inserted(2))) {
            val declarations = listOf(declared(text, AffectedKind.CLASSLIKE, text.dropLast(1), "C"))

            assertEquals(
                listOf(Triple("C", 1, text.count { it == '\n' })),
                mapped(mapAffectedDeclarations(declarations, lines(text), listOf(range))),
                text,
            )
        }
    }

    @Test
    fun `a declaration inside a function is local, so its lines map to the function`() {
        val text = "fun f() {\n    fun g() {\n        work()\n    }\n}\n"
        val declarations =
            listOf(
                declared(text, AffectedKind.FUNCTION, text.dropLast(1), "f"),
                declared(text, AffectedKind.FUNCTION, "fun g() {\n        work()\n    }", "g"),
            )

        assertEquals(
            listOf(Triple("f", 1, 5)),
            mapped(mapAffectedDeclarations(declarations, lines(text), listOf(changed(3)))),
        )
    }

    @Test
    fun `a line inside no declaration is unmapped and each declaration maps once`() {
        val text = "package demo\n\nfun a() =\n    1\n"
        val declarations = listOf(declared(text, AffectedKind.FUNCTION, "fun a() =\n    1", "a"))

        val mapping = mapAffectedDeclarations(declarations, lines(text), listOf(changed(1, 4)))

        assertEquals(listOf(Triple("a", 3, 4)), mapped(mapping))
        assertEquals(listOf(1, 2), checkNotNull(mapping).unmapped)
    }

    @Test
    fun `offsets count UTF-16 units after a byte order mark, with each CRLF as one newline`() {
        val text = "﻿val é = \"😀\"\r\nfun b() = 2\r\n"
        // Kast numbers the document without the mark and with LF: line 1 holds 12 UTF-16 units, so line 2 starts at 13.
        val b = AffectedDeclaration("exact:v5:b", AffectedKind.FUNCTION, 13, 24, "b")
        val e = AffectedDeclaration("exact:v5:e", AffectedKind.PROPERTY, 0, 12, "é")

        val mapping = mapAffectedDeclarations(listOf(e, b), lines(text), listOf(changed(2)))

        assertEquals(listOf(Triple("b", 2, 2)), mapped(mapping))
    }

    @Test
    fun `a declaration outside the file as Kast numbers it maps nothing`() {
        val text = "fun a() = 1\n"
        val beyond = AffectedDeclaration("exact:v5:a", AffectedKind.FUNCTION, 0, 40, "a")

        assertNull(mapAffectedDeclarations(listOf(beyond), lines(text), listOf(changed(1))))
    }
}
