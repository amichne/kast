package support.architecture

/** References to an ambient JVM service, including handles used by lambdas and method references. */
internal object AmbientJvmEffects {
    fun classify(target: JvmMember): ForbiddenEffect? {
        val owner = target.owner.internalName
        val name = target.name.value
        val descriptor = target.descriptor.value
        return when (owner) {
            "java/lang/System" -> when (name) {
                "nanoTime", "currentTimeMillis" -> ForbiddenEffect.SYSTEM_CLOCK
                "getenv", "getProperty", "getProperties", "setProperty", "setProperties", "clearProperty" ->
                    ForbiddenEffect.PROCESS_ENVIRONMENT
                else -> null
            }
            "java/lang/Boolean" -> environment(name == "getBoolean")
            "java/lang/Integer" -> environment(name == "getInteger")
            "java/lang/Long" -> environment(name == "getLong")
            "java/nio/file/Path" -> filesystem(name == "of")
            "java/nio/file/Paths" -> filesystem(name == "get")
            "java/nio/file/FileSystems" -> filesystem(name == "getDefault")
            "java/nio/file/spi/FileSystemProvider" -> filesystem(name == "installedProviders")
            "java/io/File" -> filesystem(name == "<init>" || name == "toPath")
            "java/nio/file/Files" -> filesystem(
                (name == "createTempFile" || name == "createTempDirectory") && descriptor.startsWith("(Ljava/lang/String;"),
            )
            "java/time/Clock" -> clock(
                name == "system" || name == "systemUTC" || name == "systemDefaultZone" ||
                    name == "tickMillis" || name == "tickSeconds" || name == "tickMinutes",
            )
            "java/time/InstantSource" -> clock(name == "system")
            "java/util/Date" -> clock(name == "<init>" && descriptor == "()V")
            "java/util/Calendar" -> clock(name == "getInstance")
            "java/util/GregorianCalendar" -> clock(name == "<init>" && !descriptor.startsWith("(I"))
            "java/time/ZoneId" -> environment(name == "systemDefault")
            "java/util/TimeZone" -> environment(name == "getDefault")
            "java/util/Locale" -> environment(name == "getDefault")
            "kotlin/time/Clock\$System" -> clock(name == "now")
            "kotlin/time/TimeSource\$Monotonic", "kotlin/time/MonotonicTimeSource" ->
                clock(name == "markNow" || name.startsWith("markNow-") || name == "read")
            else -> when {
                owner.startsWith("java/time/") ->
                    clock(name == "now" && !descriptor.startsWith("(Ljava/time/Clock;"))
                owner.startsWith("kotlin/io/path/") -> filesystem(name == "Path")
                else -> random(readsRandomSource(owner, name, descriptor))
            }
        }
    }

    // A caller that supplies the seed or the generator decides the values, so these forms are not ambient.
    private fun readsRandomSource(owner: String, name: String, descriptor: String): Boolean =
        when (owner) {
            "java/util/UUID" -> name == "randomUUID"
            "java/lang/Math", "java/lang/StrictMath" -> name == "random"
            // A seed makes these generators repeatable, but never SecureRandom.
            "java/util/Random", "java/util/SplittableRandom" -> name == "<init>" && descriptor == "()V"
            "java/security/SecureRandom" -> name == "<init>" || name.startsWith("getInstance")
            "java/util/concurrent/ThreadLocalRandom" -> name == "current"
            "java/util/random/RandomGenerator" -> name == "getDefault" || name == "of"
            "java/util/random/RandomGeneratorFactory" -> name == "create" && descriptor.startsWith("()")
            "java/util/Collections" -> name == "shuffle" && descriptor == "(Ljava/util/List;)V"
            "kotlin/random/Random" -> name == "Default"
            "kotlin/random/Random\$Default" -> true
            "kotlin/uuid/Uuid\$Companion" -> name.startsWith("random") || name.startsWith("generate")
            else ->
                (owner.startsWith("kotlin/collections/") || owner.startsWith("kotlin/sequences/")) &&
                    (name == "shuffle" || name == "shuffled") &&
                    "Random;" !in descriptor
        }

    private fun clock(read: Boolean) = if (read) ForbiddenEffect.SYSTEM_CLOCK else null
    private fun filesystem(read: Boolean) = if (read) ForbiddenEffect.DEFAULT_FILESYSTEM else null
    private fun random(read: Boolean) = if (read) ForbiddenEffect.RANDOM_SOURCE else null
    private fun environment(read: Boolean) = if (read) ForbiddenEffect.PROCESS_ENVIRONMENT else null
}
