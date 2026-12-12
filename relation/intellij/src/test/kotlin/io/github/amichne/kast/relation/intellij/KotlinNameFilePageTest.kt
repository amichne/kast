package io.github.amichne.kast.relation.intellij

import com.intellij.testFramework.LightVirtualFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KotlinNameFilePageTest {
    @Test
    fun `file pages stay bounded and preserve path order across reordered and repeated index hits`() {
        val files = List(1025) { LightVirtualFile("File${1000 + it}.kt") }
        val first = KotlinNameFilePage()
        for (file in files.asReversed()) {
            first.offer(file)
            assertTrue(first.files.size <= 512)
        }
        assertEquals(files.take(512), first.files.toList())

        val second = checkNotNull(first.next())
        files.forEach(second::offer)
        files.asReversed().forEach(second::offer)
        assertEquals(files.subList(512, 1024), second.files.toList())

        val last = checkNotNull(second.next())
        files.asReversed().forEach(last::offer)
        assertEquals(listOf(files.last()), last.files.toList())
        assertNull(last.next())
    }

    @Test
    fun `a repeated path on a full page needs no further index pass`() {
        val files = List(512) { LightVirtualFile("File${1000 + it}.kt") }
        val page = KotlinNameFilePage()
        files.forEach(page::offer)
        files.asReversed().forEach(page::offer)
        assertEquals(files, page.files.toList())
        assertNull(page.next())
    }
}
