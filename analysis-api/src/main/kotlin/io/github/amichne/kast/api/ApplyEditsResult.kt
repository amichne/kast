package io.github.amichne.kast.api

import kotlinx.serialization.Serializable

@Serializable
data class ApplyEditsResult(
    val applied: List<TextEdit>,
    val affectedFiles: List<String>,
    val createdFiles: List<String> = emptyList(),
    val deletedFiles: List<String> = emptyList(),
    val schemaVersion: Int = SCHEMA_VERSION,
)
