package shared

expect fun platform(): String //#expect-platform

fun common(): Int = 1 //#common

fun describe(): String = platform() + common() //#describe
