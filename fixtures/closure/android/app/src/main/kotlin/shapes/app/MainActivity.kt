package shapes.app

import android.app.Activity
import android.os.Bundle
import android.widget.TextView
import shapes.data.articleSource
import shapes.data.latest
import shapes.model.describe
import shapes.search.SearchKey
import shapes.shared.androidGreeting
import shapes.topic.TopicKey

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.title)
        setContentView(TextView(this).also { it.text = screenText() }) //#screen-text-call
    }

    private fun screenText(): String {
        val article = describe(articleSource().latest()) //#app-describe
        val keys = listOf(SearchKey("kotlin"), TopicKey("android")) //#app-keys
        return "${androidGreeting()} $article $keys" //#app-greeting
    }
}
