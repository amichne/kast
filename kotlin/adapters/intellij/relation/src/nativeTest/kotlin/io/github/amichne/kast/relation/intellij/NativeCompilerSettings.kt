package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.module.Module
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.idea.facet.getOrCreateConfiguredFacet

/** Gives the Kotlin facet of this module Kotlin 2.4 and the settings of [configure]. */
internal fun Module.compileWith(configure: K2JVMCompilerArguments.() -> Unit) =
    ApplicationManager.getApplication().invokeAndWait {
        val models = ProjectDataManager.getInstance().createModifiableModelsProvider(project)
        try {
            getOrCreateConfiguredFacet(modelsProvider = models, useProjectSettings = false, commitModel = true) {
                configuration.settings.compilerArguments =
                    K2JVMCompilerArguments().apply {
                        languageVersion = "2.4"
                        apiVersion = "2.4"
                        autoAdvanceLanguageVersion = false
                        autoAdvanceApiVersion = false
                        configure()
                    }
            }
        } finally {
            models.dispose()
        }
    }
