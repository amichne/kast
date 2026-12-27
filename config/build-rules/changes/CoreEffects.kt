package buildrulesprobe

import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.UUID

fun readsClock(): Instant = Instant.now()

fun readsRandom(): UUID = UUID.randomUUID()

fun readsRandomLater(): () -> Double = Math::random

fun readsEnvironment(): String? = System.getenv("HOME")

fun choosesFilesystem(): Path = Path.of("settings")

fun readsFile(path: Path): String = Files.readString(path)

fun walksFiles(path: Path): Long = Files.walk(path).use { it.count() }

fun writesFile(path: Path): Path = Files.writeString(path, "value")

fun readsNetwork(uri: URI): Int = uri.toURL().openStream().use { it.read() }
