package shared

actual fun platform(): String = "js" //#js-platform

fun onJs(): String = platform() + common() //#on-js
