package io.github.amichne.kast.protocol.contract

private val plainShellWord = Regex("[A-Za-z0-9_./:@%+=-]+")

/** One argument of a command that a message names. It pastes into a POSIX shell. */
fun shellWord(value: String): String =
    if (plainShellWord.matches(value)) value else "'" + value.replace("'", "'\\''") + "'"
