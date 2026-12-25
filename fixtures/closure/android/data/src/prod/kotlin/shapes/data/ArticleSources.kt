package shapes.data

import shapes.model.Article

fun articleSource(): ArticleSource = StoredArticles()

private class StoredArticles : ArticleSource {
    override fun load(): List<Article> = listOf(Article(2, "stored")) //#prod-article
}
