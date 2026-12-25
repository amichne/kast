plugins {
    id("com.android.library")
}

android {
    namespace = "shapes.data"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    flavorDimensions += "content"
    productFlavors {
        create("demo") { dimension = "content" }
        create("prod") { dimension = "content" }
    }
}

dependencies {
    api(project(":model"))
    testImplementation(kotlin("test-junit"))
}
