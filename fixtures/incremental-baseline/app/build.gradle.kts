plugins { id("fixture.kotlin") }
apply(from = "../shared/sources.gradle")
kotlin.sourceSets.named("main") { kotlin.srcDir(extra["extraSources"]!!) }
dependencies { implementation(libs.jimfs) }
configurations.named("compileClasspath") { resolutionStrategy.activateDependencyLocking() }
