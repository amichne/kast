plugins {
    id("com.android.application")
}

android {
    namespace = "shapes.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "shapes.app"
        minSdk = 26
    }
    flavorDimensions += "content"
    productFlavors {
        create("demo") { dimension = "content" }
        create("prod") { dimension = "content" }
    }
}

dependencies {
    implementation(project(":data"))
    implementation(project(":search:api"))
    implementation(project(":shared"))
    implementation(project(":topic:api"))
    testImplementation(kotlin("test-junit"))
}
