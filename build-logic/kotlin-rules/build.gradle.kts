plugins { `kotlin-dsl` }

// A build cannot apply a plugin that it compiles. This build compiles the rules for build-logic only. The main
// source set of build-logic compiles the same files again, for the product modules, and checks them there.
gradlePlugin {
    plugins.create("buildLogicRules") {
        id = "kast.build-logic-rules"
        implementationClass = "conventions.BuildLogicRules"
    }
}

dependencies {
    implementation(libs.detekt.gradle.plugin)
    // Gradle runs the rules with its own Kotlin library. Without this line, an IDE import resolves the older one that
    // Detekt names. No build task needs that one, so the development image does not hold it and indexes it again.
    implementation(embeddedKotlin("stdlib"))
    // The build that applies the rules supplies its own Kotlin plugin.
    compileOnly(embeddedKotlin("gradle-plugin"))
}
