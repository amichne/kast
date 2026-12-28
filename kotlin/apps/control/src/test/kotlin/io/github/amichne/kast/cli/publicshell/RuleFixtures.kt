package io.github.amichne.kast.cli.publicshell

/** One committed rule and a baseline of it. */
internal object RuleFixtures {
    val rule = text("rule-file")
    val baseline = text("rule-baseline")

    fun text(directory: String, name: String = "no-direct-save"): String =
        checkNotNull(RuleFixtures::class.java.getResourceAsStream("/$directory/$name.json")) {
                "No fixture $directory/$name"
            }
            .use { it.readBytes().decodeToString() }
}
