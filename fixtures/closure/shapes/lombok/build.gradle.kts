plugins {
    kotlin("jvm")
    kotlin("plugin.lombok")
}

dependencies {
    compileOnly("org.projectlombok:lombok:1.18.48")
    annotationProcessor("org.projectlombok:lombok:1.18.48")
}
