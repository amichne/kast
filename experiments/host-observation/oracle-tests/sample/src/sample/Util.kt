package sample

inline fun wrap(text: String): String = "<" + text + ">"

fun each(items: List<String>, block: (String) -> Unit) {
    for (item in items) block(item)
}
