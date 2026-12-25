package shapes.data

import kotlin.test.Test
import kotlin.test.assertEquals
import shapes.model.Article

class NewestTest {
    @Test
    fun newestHasTheHighestId() {
        val articles = listOf(Article(1, "old"), Article(2, "new")) //#test-articles
        assertEquals("new", newest(articles).title) //#test-newest
    }
}
