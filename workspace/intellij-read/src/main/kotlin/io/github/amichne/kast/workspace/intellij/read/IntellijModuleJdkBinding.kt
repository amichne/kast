package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.JavaSdkType
import com.intellij.openapi.roots.InheritedJdkOrderEntry
import com.intellij.openapi.roots.JdkOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.OrderRootType
import com.intellij.util.concurrency.annotations.RequiresReadLock
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.kotlin.idea.facet.KotlinFacet
import org.jetbrains.kotlin.platform.jvm.isJvm

/** A module or SDK name, clipped so that binding evidence stays bounded. */
@JvmInline
value class ModuleJdkText private constructor(val value: String) {
    companion object {
        const val MAXIMUM_CHARACTERS = 160

        fun of(raw: String): ModuleJdkText = ModuleJdkText(raw.take(MAXIMUM_CHARACTERS))
    }
}

/** Whether the module names its own SDK or inherits the project SDK. */
enum class ModuleJdkSource {
    MODULE,
    PROJECT,
}

/** Whether Kotlin analyzes the module for the JVM, which requires a JDK on its classpath. */
enum class ModuleJdkRequirement {
    JVM,
    NOT_JVM,
}

/** Raw facts about one bound SDK, read inside the caller's read action. */
data class BoundSdkObservation(
    val name: String,
    val type: String,
    val java: Boolean,
    val classRoots: Int,
)

/**
 * Raw facts about one module's SDK, read inside the caller's read action. [declaredName] is the SDK name the module or
 * its project names, absent when neither names one. [bound] is the SDK that name resolves to in the IDE profile.
 */
data class ModuleJdkObservation(
    val module: String,
    val requirement: ModuleJdkRequirement,
    val source: ModuleJdkSource,
    val declaredName: String?,
    val bound: BoundSdkObservation?,
)

/** Why a JVM module's analysis classpath has no resolved JDK. Each case keeps the SDK facts that identify it. */
sealed interface ModuleJdkFailure {
    /** Neither the module nor the project names an SDK. */
    data object Undeclared : ModuleJdkFailure

    /** The module names an SDK that the IDE profile does not register. */
    data class Unregistered(val name: ModuleJdkText) : ModuleJdkFailure

    /** The name resolves to an SDK that is not a Java SDK. */
    data class NotJava(val name: ModuleJdkText, val type: ModuleJdkText) : ModuleJdkFailure

    /** The name resolves to a Java SDK without class roots, for example one whose home is gone. */
    data class WithoutClasses(val name: ModuleJdkText) : ModuleJdkFailure
}

/** The established fact, or its typed absence: does this module's analysis classpath include a resolved JDK? */
sealed interface ModuleJdkBinding {
    val module: ModuleJdkText

    data class Resolved(
        override val module: ModuleJdkText,
        val source: ModuleJdkSource,
        val sdk: ModuleJdkText,
        val classRoots: Int,
    ) : ModuleJdkBinding

    /** Kotlin analyzes the module for a non-JVM platform, which needs no JDK. */
    data class NotRequired(override val module: ModuleJdkText) : ModuleJdkBinding

    data class Unresolved(
        override val module: ModuleJdkText,
        val source: ModuleJdkSource,
        val failure: ModuleJdkFailure,
    ) : ModuleJdkBinding
}

/**
 * Proof transition: `ModuleJdkObservation -> ModuleJdkBinding`.
 *
 * Resolved proves that a JVM module is bound to a registered Java SDK with at least one class root. Every other JVM
 * state is [ModuleJdkBinding.Unresolved] with the finite [ModuleJdkFailure] that names its cause.
 */
fun classifyModuleJdk(observation: ModuleJdkObservation): ModuleJdkBinding {
    val module = ModuleJdkText.of(observation.module)
    if (observation.requirement == ModuleJdkRequirement.NOT_JVM) return ModuleJdkBinding.NotRequired(module)
    val bound = observation.bound
    val failure =
        when {
            bound == null ->
                observation.declaredName?.let { ModuleJdkFailure.Unregistered(ModuleJdkText.of(it)) }
                    ?: ModuleJdkFailure.Undeclared
            !bound.java -> ModuleJdkFailure.NotJava(ModuleJdkText.of(bound.name), ModuleJdkText.of(bound.type))
            bound.classRoots <= 0 -> ModuleJdkFailure.WithoutClasses(ModuleJdkText.of(bound.name))
            else ->
                return ModuleJdkBinding.Resolved(
                    module,
                    observation.source,
                    ModuleJdkText.of(bound.name),
                    bound.classRoots,
                )
        }
    return ModuleJdkBinding.Unresolved(module, observation.source, failure)
}

/** Live observation of module SDK bindings; IntelliJ values stay inside the caller's read action. */
/** The JDK binding of a module that a source classification named, or why that module no longer resolves. */
sealed interface ModuleJdkLookup {
    data class Observed(val binding: ModuleJdkBinding) : ModuleJdkLookup

    data object ModuleUnavailable : ModuleJdkLookup
}

object IntellijModuleJdkBindings {
    @RequiresReadLock fun observe(module: Module): ModuleJdkBinding = classifyModuleJdk(observation(module))

    /** Reads the binding of the module that [IntellijProjectFileClassification.Source] proved owns a file. */
    @RequiresReadLock
    fun observe(project: Project, owner: IntellijModuleIdentity): ModuleJdkLookup =
        when (val module = ModuleManager.getInstance(project).findModuleByName(owner.value)) {
            null -> ModuleJdkLookup.ModuleUnavailable
            else -> ModuleJdkLookup.Observed(observe(module))
        }

    @RequiresReadLock
    fun observation(module: Module): ModuleJdkObservation {
        val roots = ModuleRootManager.getInstance(module)
        // The JDK order entry keeps the declared name even when the profile resolves it to nothing.
        val entry = roots.orderEntries.filterIsInstance<JdkOrderEntry>().firstOrNull()
        val sdk = roots.sdk
        return ModuleJdkObservation(
            module = module.name,
            requirement = requirement(module),
            source = if (entry is InheritedJdkOrderEntry) ModuleJdkSource.PROJECT else ModuleJdkSource.MODULE,
            declaredName = entry?.jdkName,
            bound =
                sdk?.let {
                    BoundSdkObservation(
                        name = it.name,
                        type = it.sdkType.name,
                        java = it.sdkType is JavaSdkType,
                        classRoots = it.rootProvider.getFiles(OrderRootType.CLASSES).size,
                    )
                },
        )
    }

    /** A module without a Kotlin facet is a JVM module: Java modules and plain Kotlin JVM modules carry none. */
    private fun requirement(module: Module): ModuleJdkRequirement {
        val platform = KotlinFacet.get(module)?.configuration?.settings?.targetPlatform
        return if (platform == null || platform.isJvm()) ModuleJdkRequirement.JVM else ModuleJdkRequirement.NOT_JVM
    }

    /** Writes one bounded `kast_module_jdk` line; unresolved bindings come first so the cause survives clipping. */
    fun log(stage: ModuleJdkStage, bindings: Collection<ModuleJdkBinding>) {
        Logger.getInstance("io.github.amichne.kast.moduleJdk").info(moduleJdkLogLine(stage, bindings))
    }
}

/** Where the bindings were observed. */
@Serializable
enum class ModuleJdkStage {
    @SerialName("import_reuse") IMPORT_REUSE,
    @SerialName("diagnostic_check") DIAGNOSTIC_CHECK,
}

/** Bounded structured evidence: at most [MODULE_JDK_LOG_BINDINGS] bindings and the count of the rest. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class ModuleJdkLog(
    @EncodeDefault val schemaVersion: Int = 1,
    val stage: ModuleJdkStage,
    val modules: Int,
    val unresolved: Int,
    val bindings: List<ModuleJdkBindingRecord>,
    val omitted: Int,
)

@Serializable
internal sealed interface ModuleJdkBindingRecord {
    @Serializable
    @SerialName("resolved")
    data class Resolved(val module: String, val source: ModuleJdkSource, val sdk: String, val classRoots: Int) :
        ModuleJdkBindingRecord

    @Serializable @SerialName("not_required") data class NotRequired(val module: String) : ModuleJdkBindingRecord

    @Serializable
    @SerialName("undeclared")
    data class Undeclared(val module: String, val source: ModuleJdkSource) : ModuleJdkBindingRecord

    @Serializable
    @SerialName("unregistered")
    data class Unregistered(val module: String, val source: ModuleJdkSource, val sdk: String) : ModuleJdkBindingRecord

    @Serializable
    @SerialName("not_java")
    data class NotJava(val module: String, val source: ModuleJdkSource, val sdk: String, val sdkType: String) :
        ModuleJdkBindingRecord

    @Serializable
    @SerialName("without_classes")
    data class WithoutClasses(val module: String, val source: ModuleJdkSource, val sdk: String) : ModuleJdkBindingRecord
}

internal const val MODULE_JDK_LOG_BINDINGS = 16

private val moduleJdkJson = Json { encodeDefaults = false }

internal fun moduleJdkLogLine(stage: ModuleJdkStage, bindings: Collection<ModuleJdkBinding>): String {
    val ordered = bindings.sortedBy { if (it is ModuleJdkBinding.Unresolved) 0 else 1 }
    val shown = ordered.take(MODULE_JDK_LOG_BINDINGS)
    val log =
        ModuleJdkLog(
            stage = stage,
            modules = bindings.size,
            unresolved = bindings.count { it is ModuleJdkBinding.Unresolved },
            bindings = shown.map(ModuleJdkBinding::record),
            omitted = bindings.size - shown.size,
        )
    return "kast_module_jdk " + moduleJdkJson.encodeToString(ModuleJdkLog.serializer(), log)
}

private fun ModuleJdkBinding.record(): ModuleJdkBindingRecord =
    when (this) {
        is ModuleJdkBinding.Resolved -> ModuleJdkBindingRecord.Resolved(module.value, source, sdk.value, classRoots)
        is ModuleJdkBinding.NotRequired -> ModuleJdkBindingRecord.NotRequired(module.value)
        is ModuleJdkBinding.Unresolved ->
            when (val cause = failure) {
                ModuleJdkFailure.Undeclared -> ModuleJdkBindingRecord.Undeclared(module.value, source)
                is ModuleJdkFailure.Unregistered ->
                    ModuleJdkBindingRecord.Unregistered(module.value, source, cause.name.value)
                is ModuleJdkFailure.NotJava ->
                    ModuleJdkBindingRecord.NotJava(module.value, source, cause.name.value, cause.type.value)
                is ModuleJdkFailure.WithoutClasses ->
                    ModuleJdkBindingRecord.WithoutClasses(module.value, source, cause.name.value)
            }
    }
