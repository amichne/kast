package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.CallbackDependencyContract
import io.github.amichne.kast.relation.contract.CallbackDependencyContractAuthority

/** These fixtures read binary and reviewed contracts; a declared effect contract here is a fixture failure. */
internal val CallbackDependencyContract.binary: CallbackDependencyContractAuthority.Binary
    get() = authority as CallbackDependencyContractAuthority.Binary
