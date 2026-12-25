package shapes.shared

import android.os.Build
import shapes.topic.TopicKey

actual fun platformName(): String = "Android ${Build.VERSION.SDK_INT}"

fun androidGreeting(): String = greeting() //#android-greeting

fun androidTopic(): TopicKey = TopicKey(androidGreeting()) //#android-topic
