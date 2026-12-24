package io.github.amichne.kast.change.contract

internal fun sha256Hex(bytes: ByteArray): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(separator = "") { byte ->
        "%02x".format(byte)
    }
