package shapes.shared

expect fun platformName(): String //#platform-expect

fun greeting(): String = "Hello from ${platformName()}" //#greeting
