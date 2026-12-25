package shapes.data

import shapes.model.Article

fun articleSource(): ArticleSource = DemoArticles() //#demo-source

private class DemoArticles : ArticleSource { //#demo-articles
    override fun load(): List<Article> = listOf(Article(1, "demo")) //#demo-article
}
