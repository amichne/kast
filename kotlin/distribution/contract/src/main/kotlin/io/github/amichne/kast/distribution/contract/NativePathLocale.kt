package io.github.amichne.kast.distribution.contract

/**
 * The locale of each JVM that Kast starts with its own environment.
 *
 * On Linux a JVM converts file names with the character set of its locale. Without a locale this is ASCII. A file name
 * such as `Größe.kt` is then not readable and `Path.of` refuses it, so the JVM cannot observe that file.
 */
object NativePathLocale {
    val environment: Map<String, String> = mapOf("LC_CTYPE" to "C.UTF-8")
}
