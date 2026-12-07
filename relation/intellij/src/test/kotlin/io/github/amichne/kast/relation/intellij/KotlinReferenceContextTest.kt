package io.github.amichne.kast.relation.intellij

import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.RelationReferenceContext
import java.nio.file.Path
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** PSI-only syntax context proof (#1518). K1 supplies the parser; this does not claim K2 resolution. */
class KotlinReferenceContextTest {
    @Test
    fun `callable reference names are values while their receivers and enclosing calls stay code`(@TempDir home: Path) =
        KotlinCallOwnershipTest().withParser(home) { factory ->
            val file =
                factory.createFile(
                    """
                    fun usage(router: Router, parts: Flux<PartEvent>) {
                        router.add(::build)
                        parts.map(PartEvent::content)
                        build()
                    }
                    """
                        .trimIndent()
                )
            val names =
                PsiTreeUtil.findChildrenOfType(file, KtNameReferenceExpression::class.java)
                    .groupBy({ it.getReferencedName() }, { it.referenceContext() })
            assertEquals(
                listOf(RelationReferenceContext.CALLABLE_REFERENCE, RelationReferenceContext.CODE),
                names.getValue("build"),
                "bound ::build is a value; build() is a call",
            )
            assertEquals(listOf(RelationReferenceContext.CALLABLE_REFERENCE), names.getValue("content"))
            assertEquals(
                listOf(RelationReferenceContext.TYPE, RelationReferenceContext.CODE),
                names.getValue("PartEvent"),
                "Flux<PartEvent> is a type; the receiver of PartEvent::content is code",
            )
            assertEquals(listOf(RelationReferenceContext.CODE), names.getValue("add"))
            assertEquals(listOf(RelationReferenceContext.CODE), names.getValue("map"))
        }

    @Test
    fun `a label that names a function is neither a call nor a value`(@TempDir home: Path) =
        KotlinCallOwnershipTest().withParser(home) { factory ->
            val file =
                factory.createFile(
                    """
                    fun Extractor.asResult(): Extractor = Extractor { target ->
                        this@asResult.invoke(target)
                        asResult()
                    }
                    fun scan(items: List<Int>) {
                        items.forEach { if (it > 0) return@scan }
                    }
                    """
                        .trimIndent()
                )
            val contexts =
                PsiTreeUtil.findChildrenOfType(file, KtSimpleNameExpression::class.java)
                    .groupBy({ it.getReferencedName() }, { it.referenceContext() })
            assertEquals(
                listOf(RelationReferenceContext.LABEL, RelationReferenceContext.CODE),
                contexts.getValue("asResult"),
                "this@asResult names the receiver's function; asResult() calls it",
            )
            assertEquals(listOf(RelationReferenceContext.LABEL), contexts.getValue("scan"))
            assertEquals(listOf(RelationReferenceContext.CODE), contexts.getValue("invoke"))
        }
}
