package io.github.amichne.kast.distribution.contract

import io.github.amichne.kast.kernel.Refinement

enum class NativeControlEntry(val selector: String) {
    MANAGEMENT("management"),
    QUERY("query"),
    JQ("jq"),
    /**
     * The MCP server entry of earlier Control versions. Process selection still recognizes it, so reset and shutdown
     * stop such a process; this Control serves no MCP and refuses the entry.
     */
    RETIRED_MCP("mcp"),
    SERVICE("service"),
    DAEMON("daemon"),
    INSTALLER("installer"),
    ARCHIVE_TRAINING("archive-training"),
}

data class NativeControlInvocation(val entry: NativeControlEntry, val arguments: List<String>)

enum class NativeControlFailure {
    ENTRYPOINT_REJECTED
}

/** OS process arguments include native runtime options before the application's selector. */
fun admitNativeControlProcessInvocation(
    arguments: List<String>
): Refinement<NativeControlInvocation, NativeControlFailure> =
    admitNativeControlInvocation(
        arguments.dropWhile { argument ->
            (argument.startsWith("-D") && '=' in argument) ||
                argument.startsWith("-Djdk.graal.") ||
                argument.startsWith("-Dgraal.") ||
                argument.startsWith("-XX:") ||
                listOf("-Xmn", "-Xms", "-Xmx", "-Xss").any { argument.startsWith(it) }
        }
    )

fun admitNativeControlInvocation(arguments: List<String>): Refinement<NativeControlInvocation, NativeControlFailure> {
    val first = arguments.firstOrNull()
    if (first == null || !first.startsWith("--internal-entrypoint="))
        return Refinement.Refined(NativeControlInvocation(NativeControlEntry.MANAGEMENT, arguments))

    val selector = first.removePrefix("--internal-entrypoint=")
    val entry = NativeControlEntry.entries.find { it.selector == selector }
    if (entry == null || (entry == NativeControlEntry.ARCHIVE_TRAINING && arguments.size != 1))
        return Refinement.Rejected(NativeControlFailure.ENTRYPOINT_REJECTED)
    return Refinement.Refined(NativeControlInvocation(entry, arguments.drop(1)))
}
