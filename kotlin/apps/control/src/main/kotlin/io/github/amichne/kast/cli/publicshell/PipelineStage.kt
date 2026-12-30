package io.github.amichne.kast.cli.publicshell

/** Reads the value of one stage flag. A missing step means that the value is not one the flag accepts. */
internal fun interface PipelineStage {
    operator fun invoke(raw: String, domain: CliSourceDomain?): CliStep?
}

/** The flags that add one stage each, in argv order. Every other flag configures the source or the output. */
internal val pipelineStages: Map<PublicCliFlag, PipelineStage> =
    mapOf(
        PublicCliFlag.RELATION to
            PipelineStage { raw, domain ->
                CliRelation.entries.singleOrNull { it.spelling == raw }?.let { CliExpandRelation(it, domain) }
            },
        PublicCliFlag.VISIBILITY to
            PipelineStage { raw, _ -> spelledValues(raw, CliVisibility::spelling)?.where(CliPredicate::Visibility) },
        PublicCliFlag.MODIFIER to
            PipelineStage { raw, _ -> spelledValues(raw, CliModifier::spelling)?.where(CliPredicate::Modifier) },
        PublicCliFlag.MODALITY to
            PipelineStage { raw, _ -> spelledValues(raw, CliModality::spelling)?.where(CliPredicate::Modality) },
        PublicCliFlag.ANNOTATION to PipelineStage { raw, _ -> CliWhere(CliPredicate.Annotation(raw)) },
        PublicCliFlag.RECEIVER_TYPE to declaredType(CliTypePosition.RECEIVER),
        PublicCliFlag.PARAMETER_TYPE to declaredType(CliTypePosition.PARAMETER),
        PublicCliFlag.RETURN_TYPE to declaredType(CliTypePosition.RETURN),
        PublicCliFlag.PARAMETERS to PipelineStage { raw, _ -> CliWhere(CliPredicate.Parameters(raw)) },
        PublicCliFlag.NONE to
            PipelineStage { raw, _ ->
                CliAbsentFact.entries.singleOrNull { it.spelling == raw }?.let { CliWhere(CliPredicate.None(it)) }
            },
        PublicCliFlag.NOT_CALLED_IN to PipelineStage { raw, _ -> CliWhere(CliPredicate.NotCalledIn(sourcesIn(raw))) },
        PublicCliFlag.INTERSECT to PipelineStage { raw, _ -> CliIntersect(CliRetainedInput(raw)) },
        PublicCliFlag.UNION to PipelineStage { raw, _ -> CliUnion(CliRetainedInput(raw)) },
        PublicCliFlag.MINUS to PipelineStage { raw, _ -> CliDifference(CliRetainedInput(raw)) },
        PublicCliFlag.WITH to PipelineStage { raw, _ -> CliJoin(CliJoinMode.Semi, CliRetainedInput(raw)) },
        PublicCliFlag.WITHOUT to PipelineStage { raw, _ -> CliJoin(CliJoinMode.Anti, CliRetainedInput(raw)) },
    )

private fun declaredType(position: CliTypePosition) = PipelineStage { raw, _ ->
    CliWhere(CliPredicate.DeclaredType(position, raw))
}

/** Every imported source below [directory], also generated and test source. */
private fun sourcesIn(directory: String): CliSourceDomain =
    CliSourceDomain(
        sourceSets = null,
        directory = directory,
        sourcePolicy = CliSourcePolicy.PRODUCTION_AND_TEST,
        generatedSources = CliGeneratedSources.INCLUDE,
    )
