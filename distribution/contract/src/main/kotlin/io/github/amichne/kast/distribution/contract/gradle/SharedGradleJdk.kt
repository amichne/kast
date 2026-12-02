package io.github.amichne.kast.distribution.contract.gradle

/**
 * A copy of the bundled JBR keyed by its content. Kast builds that bundle the same JBR name the same path, so Gradle
 * keeps its daemons and the IDE keeps its JDK entry across upgrades.
 */
object SharedGradleJdk {
    /** The Java home of the shared copy. Absent means the Host's own JBR serves Gradle and the project SDK. */
    const val HOST_PROPERTY: String = "kast.gradle.java.home"
}
