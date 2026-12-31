plugins { id("fixture.kotlin") }
dependencies { implementation(libs.jimfs) }
configurations.named("compileClasspath") { resolutionStrategy.activateDependencyLocking() }
