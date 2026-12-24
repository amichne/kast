package conventions.syntax

import org.jetbrains.kotlin.CoreEnvironmentDeprecation
import org.jetbrains.kotlin.cli.create
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.com.intellij.psi.PsiErrorElement
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory

/** Parses Kotlin without resolution. It has no symbol, type, or binding evidence. */
internal class KotlinSyntax(name: String) : AutoCloseable {
    sealed interface Parse {
        data class Parsed(val file: KtFile) : Parse

        data class Malformed(val line: Int) : Parse
    }

    private val disposable = Disposer.newDisposable(name)
    // The pinned legacy environment supplies PSI parsing only; no K1 semantic analysis is performed.
    @OptIn(CoreEnvironmentDeprecation::class)
    private val environment =
        KotlinCoreEnvironment.createForProduction(
            disposable,
            CompilerConfiguration.create(),
            EnvironmentConfigFiles.JVM_CONFIG_FILES,
        )
    private val factory = KtPsiFactory(environment.project, false)

    fun parse(path: String, content: String): Parse {
        val file = factory.createFile(path.substringAfterLast('/'), content)
        return when (val syntax = PsiTreeUtil.findChildOfType(file, PsiErrorElement::class.java)) {
            null -> Parse.Parsed(file)
            else -> Parse.Malformed(line(content, syntax.textOffset))
        }
    }

    override fun close() = Disposer.dispose(disposable)
}

internal fun line(text: String, offset: Int): Int = text.take(offset).count { it == '\n' } + 1

internal fun validKotlinPath(path: String): Boolean =
    (path.endsWith(".kt") || path.endsWith(".kts")) &&
        path.none { it.isISOControl() || it == '\\' || it == ':' } &&
        path.split('/').none { it.isEmpty() || it == "." || it == ".." }
