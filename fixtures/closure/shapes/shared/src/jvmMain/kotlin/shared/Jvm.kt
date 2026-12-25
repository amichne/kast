package shared

actual fun platform(): String = "jvm" //#jvm-platform

fun onJvm(): String = platform() + common() //#on-jvm
