plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    android {
        namespace = "shapes.shared"
        compileSdk = 36
        minSdk = 26
    }
    jvm()
    sourceSets {
        androidMain.dependencies { implementation(project(":topic:api")) }
    }
}
