package conventions.syntax

import kotlinx.serialization.Serializable

/** What Gradle passes to one isolated parser process. [sources] are relative to [root]. */
@Serializable
data class KotlinScanRequest(val root: String, val baseline: String, val sources: List<String>, val report: String)
