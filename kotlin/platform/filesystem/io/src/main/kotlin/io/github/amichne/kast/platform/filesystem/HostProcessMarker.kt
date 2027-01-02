package io.github.amichne.kast.platform.filesystem

import java.nio.file.Path

/**
 * What a launch found in the IDE's `.lock`, which holds only the process number of the Host that wrote it. A Host that
 * the machine or the OS ended leaves it. IntelliJ then refuses to start while any process or thread with that number
 * runs its executable, and after a restart that can be the new Host itself.
 */
enum class HostProcessMarker {
    ABSENT,
    /** The writer has exited, so the launch removes the marker. */
    EXITED_WRITER,
    /** The marked process can be the writer. IntelliJ decides. */
    POSSIBLE_WRITER,
    /** The file is no process marker, or this launch cannot read it. IntelliJ decides. */
    UNREADABLE;

    companion object {
        fun path(profile: Path): Path = profile.resolve(".lock")
    }
}
