package conventions

import org.gradle.api.tasks.CacheableTask

@CacheableTask
abstract class VerifyJsonContractsTask : KotlinScanTask() {
    override val scanner = "conventions.jsoncontracts.JsonContractsMain"
    override val repair = "migrate the reported expressions to DTOs; do not expand allowances."
}
