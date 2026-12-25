plugins {
    id("com.android.library")
}

android {
    namespace = "shapes.topic"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
}

dependencies {
    // No repository has this library. Kast must import the module without it, as IDEA does for a JVM module.
    testImplementation("shapes.absent:library:1.0")
}
