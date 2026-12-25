package shapes.model

data class Article(val id: Int, val title: String) //#article

fun describe(article: Article): String = article.title //#describe
