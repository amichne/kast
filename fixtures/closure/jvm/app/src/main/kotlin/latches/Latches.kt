// Kotlin lets a file declare a package that its directory does not name, so this file sees the package's Java types.
package app

internal class Hook : Latch { //#latch-hook
    override fun hold(): Int = 2 //#latch-hook-hold
}

internal fun latched(): Int { //#latch-latched
    val latch = Latch.closed() //#latch-closed-kotlin
    return latch.hold() + Bolt(3).width //#latch-hold-kotlin
}

internal fun widened(gap: Gap): Int { //#latch-widened
    val called = gap.wide() //#latch-gap-called
    return called + gap.wide //#latch-gap-read
}
