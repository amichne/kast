package io.github.amichne.kast.symbol.intellij

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiRecordComponent
import com.intellij.psi.PsiTypeParameter
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolCompilation
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryQualification
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolNameDiscoveryKind
import io.github.amichne.kast.workspace.intellij.read.UnreadSourceEvidence
import io.github.amichne.kast.workspace.intellij.read.UnreadSources
import java.nio.file.Path
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/** The files that no import can read and that can hold a declaration that one discovery asks for. */
internal class UnreadDeclarationSources(private val project: Project, private val unread: UnreadSources) {
    /** A discovery keeps its rows. It does not claim that they are all rows while such a file is in its scope. */
    suspend fun qualify(request: SymbolDiscoveryRequest, compilation: SymbolCompilation): SymbolCompilation =
        when (compilation) {
            is SymbolCompilation.Rejected,
            is SymbolCompilation.SourceRootsNotImported -> compilation
            is SymbolCompilation.Compiled -> {
                val files = readAction { if (unread.isEmpty) emptyList() else files(request) }
                if (files.isEmpty()) compilation
                else
                    compilation.copy(
                        outcome =
                            compilation.outcome
                                .qualifiedBy(SymbolDiscoveryQualification.SOURCE_NOT_IMPORTED)
                                .copy(unreadSources = files)
                    )
            }
        }

    private fun files(request: SymbolDiscoveryRequest): List<SymbolDiscoveryFileIdentity> =
        candidates(request).mapNotNull { file ->
            when (
                val identity =
                    SymbolDiscoveryFileIdentity.fromBoundary(
                        request.scope.lease.workspaceRoot,
                        file,
                        file.toUri().toString(),
                    )
            ) {
                is Refinement.Refined -> identity.value
                is Refinement.Rejected -> null
            }
        }

    private fun candidates(request: SymbolDiscoveryRequest): List<Path> =
        when (val target = request.target) {
            // One file of the imported model.
            is SymbolDiscoveryTarget.Location -> emptyList()
            is SymbolDiscoveryTarget.All -> sites(request, UnreadSourceEvidence.Declarations)
            is SymbolDiscoveryTarget.Text -> sites(request, UnreadSourceEvidence.Text(target.pattern.value))
            is SymbolDiscoveryTarget.TextDeclarations ->
                sites(request, UnreadSourceEvidence.NamedDeclarations(setOf(target.word.value)))
            is SymbolDiscoveryTarget.Name ->
                when (target.match) {
                    SymbolDiscoveryMatch.FUZZY -> sites(request, UnreadSourceEvidence.Declarations)
                    SymbolDiscoveryMatch.EXACT_NAME -> named(request, target.kind, target.pattern.value)
                }
        }

    private fun named(request: SymbolDiscoveryRequest, kind: SymbolNameDiscoveryKind, name: String): List<Path> =
        when (kind) {
            SymbolNameDiscoveryKind.FILE ->
                sites(request, UnreadSourceEvidence.Declarations).filter { it.fileName.toString() == name }
            SymbolNameDiscoveryKind.CLASS,
            SymbolNameDiscoveryKind.SYMBOL ->
                sites(request, UnreadSourceEvidence.NamedDeclarations(setOf(name))).filter {
                    declares(it, name, request.requestedDeclarationKinds())
                }
        }

    private fun sites(request: SymbolDiscoveryRequest, evidence: UnreadSourceEvidence): List<Path> =
        unread
            .sites(
                workspace = request.scope.lease.workspaceRoot,
                scope = request.scope.scope,
                constraints = request.constraints,
                evidence = evidence,
            )
            .map {
                it.file
            }

    /** The parser needs no import, so the declared names and kinds of an unread file are exact. */
    private fun declares(file: Path, name: String, requested: Set<CompilerSymbolKind>): Boolean {
        val text = unread.text(file)
        if (text == null) return true
        val fileName = file.fileName.toString()
        val type = if (fileName.endsWith(".java")) JavaFileType.INSTANCE else KotlinFileType.INSTANCE
        val parsed = PsiFileFactory.getInstance(project).createFileFromText(fileName, type, text)
        return PsiTreeUtil.collectElementsOfType(parsed, PsiNamedElement::class.java).any {
            it.name == name && it.declaredKinds().any(requested::contains)
        }
    }
}

/** The kinds in which a discovery can select the name of this declaration. */
private fun PsiNamedElement.declaredKinds(): Set<CompilerSymbolKind> =
    when (this) {
        is KtNamedDeclaration -> setOfNotNull(discoveryCompilerKind())
        is PsiTypeParameter -> emptySet()
        is PsiClass -> setOf(CompilerSymbolKind.CLASSLIKE)
        // The record declares the property and its accessor through this one component.
        is PsiRecordComponent -> setOf(CompilerSymbolKind.FUNCTION, CompilerSymbolKind.PROPERTY)
        is PsiMember -> inventoryFamilies()
        else -> emptySet()
    }
