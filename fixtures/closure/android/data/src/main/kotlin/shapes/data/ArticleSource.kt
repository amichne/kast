package shapes.data

import shapes.model.Article

interface ArticleSource { //#article-source
    fun load(): List<Article>
}

internal fun newest(articles: List<Article>): Article = articles.maxBy { it.id } //#newest

fun ArticleSource.latest(): Article = newest(load()) //#latest
