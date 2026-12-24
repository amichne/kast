plugins {
    kotlin("jvm")
    kotlin("plugin.allopen")
    kotlin("plugin.noarg")
    kotlin("plugin.serialization")
}

dependencies { implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0") }

allOpen { annotation("plugins.Component") }

noArg { annotation("plugins.Persistent") }
