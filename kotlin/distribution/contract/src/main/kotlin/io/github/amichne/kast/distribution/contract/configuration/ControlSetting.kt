package io.github.amichne.kast.distribution.contract.configuration

/**
 * A setting that only the Go Control executable reads, from the environment of the command that a person starts. The
 * JVM inherits that environment, so resolution ignores exactly these names there. They have no value here and cannot
 * change the identity of a workspace or a Host. Go takes the names from the generated contracts.
 */
enum class ControlSetting(
    val key: String,
    private val description: String,
    private val disclosure: ConfigurationDisclosure = ConfigurationDisclosure.PUBLIC,
    private val admittedRange: ConfigurationAdmittedRange = ConfigurationSyntax.OWNER_INPUT.range(),
) {
    BASELINE("KAST_BASELINE", "The baseline to restore when --from is absent. It wins over kast-baseline.json."),
    BASELINE_MODE(
        "KAST_BASELINE_MODE",
        "What a baseline that does not fit does when --baseline is absent.",
        admittedRange = ConfigurationAdmittedRange(finiteValues = listOf("auto", "required", "off")),
    ),
    BASELINE_HOST("KAST_BASELINE_HOST", "The one registry host that receives KAST_BASELINE_TOKEN."),
    BASELINE_USER(
        "KAST_BASELINE_USER",
        "The account of KAST_BASELINE_TOKEN, when the registry needs one.",
        ConfigurationDisclosure.SECRET_PRESENCE,
    ),
    BASELINE_TOKEN(
        "KAST_BASELINE_TOKEN",
        "The secret for KAST_BASELINE_HOST. No child process receives it.",
        ConfigurationDisclosure.SECRET_PRESENCE,
    );

    /** What a person can do after another source named this setting. */
    val advice: String
        get() =
            "$key is read only from the environment of a baseline command, not from saved settings. " +
                "A repository shares its baseline in the \"baseline\" field of kast-baseline.json."

    internal fun declaration(): ConfigurationDeclaration =
        ConfigurationDeclaration(
            key = key,
            owner = "control-go",
            description = description,
            syntax = ConfigurationSyntax.OWNER_INPUT,
            scope = ConfigurationScope.REQUEST,
            defaultValue = null,
            defaultAuthority = "owning boundary; no catalogue fallback",
            applicationBoundary = ConfigurationBoundary.REQUEST,
            identityImpact = ConfigurationImpact.LAUNCH_ONLY,
            disclosure = disclosure,
            mutability = ConfigurationMutability.USER_SETTING,
            sources = listOf(ConfigurationSource.PROCESS_ENVIRONMENT),
            children = emptyList(),
            admittedRange = admittedRange,
        )

    companion object {
        fun of(key: String): ControlSetting? = entries.singleOrNull { it.key == key }
    }
}

/** The published declarations of names that no [ConfigurationParameter] delivers to the JVM. */
internal val undeliveredDeclarations: List<ConfigurationDeclaration> =
    ControlSetting.entries.map { it.declaration() } + DerivedConfigurationDeclarations.all

/** What a source does with a name that no [ConfigurationParameter] has. */
internal sealed interface UndeclaredAssignment {
    data object Ignored : UndeclaredAssignment

    data class Refused(val reason: ConfigurationFailure) : UndeclaredAssignment
}

internal fun ConfigurationSource.undeclared(key: String): UndeclaredAssignment {
    val control = ControlSetting.of(key) != null
    val ignored =
        when (this) {
            ConfigurationSource.PROCESS_ENVIRONMENT -> control || !key.startsWith("KAST_")
            ConfigurationSource.SAVED_INSTALLATION -> UpgradedSavedSetting.entries.any { it.key == key }
            ConfigurationSource.COMMAND_LINE,
            ConfigurationSource.SAVED_WORKSPACE,
            ConfigurationSource.DEFAULT,
            ConfigurationSource.JVM_PROPERTY -> false
        }
    return if (ignored) UndeclaredAssignment.Ignored
    else
        UndeclaredAssignment.Refused(
            if (control) ConfigurationFailure.ENVIRONMENT_ONLY else ConfigurationFailure.UNKNOWN_KEY
        )
}
