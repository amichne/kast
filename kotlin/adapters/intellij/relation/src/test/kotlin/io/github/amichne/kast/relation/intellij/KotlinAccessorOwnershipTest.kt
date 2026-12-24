package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiErrorElement
import com.intellij.psi.util.PsiTreeUtil
import java.nio.file.Path
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtProperty
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** PSI-only proof that a property accessor body is owned by its property. K1 parses; K2 resolution is not claimed. */
class KotlinAccessorOwnershipTest {
    @Test
    fun `accessor bodies execute as their property while a lambda inside one stays deferred`(@TempDir home: Path) =
        KotlinCallOwnershipTest().withParser(home) { factory ->
            val file =
                factory.createFile(
                    """
                    class Holder {
                        val expression: String get() = expressionTarget()
                        val block: String get() { return blockTarget() }
                        var written: String = initializerTarget()
                            set(value) { field = setterTarget(value) }
                        val wrapped: String get() = run { lambdaTarget() }
                    }
                    val String.extension: String get() = extensionTarget()
                    """
                        .trimIndent()
                )
            assertNull(PsiTreeUtil.findChildOfType(file, PsiErrorElement::class.java))
            val properties = PsiTreeUtil.findChildrenOfType(file, KtProperty::class.java).associateBy { it.name }
            val calls = PsiTreeUtil.findChildrenOfType(file, KtCallExpression::class.java)
            fun owner(callee: String) = calls.single { it.calleeExpression?.text == callee }.nearestDeclaration()
            for ((callee, property) in
                listOf(
                    "expressionTarget" to "expression",
                    "blockTarget" to "block",
                    "setterTarget" to "written",
                    "extensionTarget" to "extension",
                    "run" to "wrapped",
                )) {
                assertSame(properties.getValue(property), (owner(callee) as ContainingDeclaration.Found).declaration)
            }
            val holder = PsiTreeUtil.findChildrenOfType(file, KtClass::class.java).single()
            assertSame(holder, (owner("initializerTarget") as ContainingDeclaration.Found).declaration)
            val deferred = owner("lambdaTarget") as ContainingDeclaration.Deferred
            assertSame(
                properties.getValue("wrapped"),
                (deferred.enclosingDeclaration() as ContainingDeclaration.Found).declaration,
            )
        }
}
