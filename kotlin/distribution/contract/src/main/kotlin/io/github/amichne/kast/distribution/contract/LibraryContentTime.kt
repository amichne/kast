package io.github.amichne.kast.distribution.contract

import java.nio.file.attribute.FileTime
import java.util.concurrent.TimeUnit

/** How many hexadecimal digits of the SHA-256 of a library file its time holds. 2^28 seconds are 8.5 years. */
const val LIBRARY_CONTENT_TIME_DIGITS: Int = 7

/**
 * The modification time that a baseline gives a library file with this SHA-256: [RUNTIME_CONTENT_TIME_SECONDS], and
 * after it the first digits of the digest as seconds. Equal files then give equal layers in each publication. The IDE
 * recognizes a changed library by its size and time, and other bytes have another time here. With one time for all
 * files, a library of equal size that a later baseline brings would look unchanged.
 *
 * The Host writes this time into the exported index, and Go writes it into the layer.
 */
fun libraryContentTime(sha256: String): FileTime =
    FileTime.from(
        RUNTIME_CONTENT_TIME_SECONDS + sha256.take(LIBRARY_CONTENT_TIME_DIGITS).toLong(HEXADECIMAL),
        TimeUnit.SECONDS,
    )

private const val HEXADECIMAL = 16
