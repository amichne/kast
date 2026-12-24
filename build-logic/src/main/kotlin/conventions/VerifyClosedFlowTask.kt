package conventions

import org.gradle.api.tasks.CacheableTask

@CacheableTask
abstract class VerifyClosedFlowTask : KotlinScanTask() {
    override val scanner = "conventions.closedflow.ClosedFlowMain"
    override val repair = "repair each new form, then lower its row; do not raise a row."
}
