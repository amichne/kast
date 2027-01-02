package io.github.amichne.kast.distribution.contract.configuration

import io.github.amichne.kast.kernel.ReadLimitValue
import java.nio.file.Path

internal sealed interface ConfigurationValue {
    class ReadLimit(val value: ReadLimitValue) : ConfigurationValue

    class MaximumHeap(val value: HostHeapPolicy.Explicit) : ConfigurationValue

    class Directory(val value: Path) : ConfigurationValue

    class Switch(val value: ConfigurationSwitch) : ConfigurationValue

    /** Bounded input for the declared owning parser; not proof of owner-specific semantic validity. */
    class OwnerInput(val value: String) : ConfigurationValue
}

internal fun ConfigurationValue.boundaryValue(): String =
    when (this) {
        is ConfigurationValue.ReadLimit -> value.value.toString()
        is ConfigurationValue.MaximumHeap -> value.heap.mebibytes.toString()
        is ConfigurationValue.Directory -> value.toString()
        is ConfigurationValue.Switch ->
            when (value) {
                ConfigurationSwitch.ENABLED -> "1"
                ConfigurationSwitch.DISABLED -> "0"
            }
        is ConfigurationValue.OwnerInput -> value
    }
