package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.Serializable

/**
 * A library that the compiler of [module] reads and that Kast cannot read. Each file of the module can use a
 * declaration of it, so no location says where a row is missing.
 */
@Serializable data class QueryUnreadableLibraryDocument(val module: ProtocolText, val library: ProtocolText)
