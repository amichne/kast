package io.github.amichne.kast.evidence.read.fixtures

import io.github.amichne.kast.evidence.read.CanonicalMaterial
import java.security.MessageDigest

/**
 * Return only the independently recorded fixture, after checking the complete pre-migration projection. These samples
 * come from c366aaa4a. NUL separators and repeated text are escaped for review.
 */
fun CanonicalMaterial.verifyFixture(owner: Class<*>, name: String): String {
    val expected =
        checkNotNull(owner.getResourceAsStream("/projections/$name.txt"))
            .bufferedReader()
            .use { it.readText() }
            .removeSuffix("\n")
            .replace("\\0", "\u0000")
            .let { if ("<LargeType*13000>" in it) it.replace("<LargeType*13000>", "LargeType".repeat(13_000)) else it }
    val bytes = expected.toByteArray(Charsets.UTF_8)
    check(length == expected.length && utf8Size() == bytes.size.toLong()) { "Changed size of $name" }
    check(sha256().contentEquals(MessageDigest.getInstance("SHA-256").digest(bytes))) { "Changed bytes of $name" }
    check(this == CanonicalMaterial.build { append(expected) }) { "Changed projection of $name" }
    return expected
}
