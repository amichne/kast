package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.DetachedVirtualFileUrl
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SingletonCollectionTest {
    @Test
    fun `singleton factories capture their argument field inside the output element`() {
        val fixture = ReviewedValueFixture()
        for ((name, facade) in listOf("listOf" to "CollectionsKt", "setOf" to "SetsKt")) {
            val file =
                SymbolDiscoveryFileIdentity.External(
                    DetachedVirtualFileUrl.parse("jar:///stdlib.jar!/kotlin/collections/$facade.class").flowRefined()
                )
            val target =
                fixture.target(
                    qualified = "kotlin.collections.$name",
                    receiver = null,
                    parameters = listOf("T"),
                    typeParameters = 1,
                    file = file,
                )
            assertEquals(
                Refinement.Rejected(ReviewedCallbackValueFailure.CALLABLE_MISMATCH),
                ReviewedOrdinaryLibraryCallable.admitSingleton(target, isVararg = true),
            )
            val selected = ReviewedOrdinaryLibraryCallable.admitSingleton(target, isVararg = false).flowRefined()
            val artifact =
                ReviewedLibraryArtifact.admit(
                        selected,
                        fixture.digest("887587c91713250ad52fe14ad9166d042c33835049890e9437f355ffc5a195b1"),
                        fixture.digest("326423198a2ad721c9c075e20db7537ad655f21bfe342a5241d874987e434531"),
                    )
                    .flowRefined()
            val endpoint =
                RelationEndpoint.resolve(fixture.enclosing.lease, fixture.enclosing.scope, target).flowRefined()
            val call = ValueInvocation.fromCompiler(fixture.enclosing, fixture.occurrence.range, endpoint).flowRefined()
            val binding = ReviewedCallValueBinding.admit(call, selected, artifact).flowRefined()
            val input =
                fixture.source(role = ValueRole.Argument(call, fixture.position(0)), owner = call.executionOwner)
            val transfer = ReviewedValueTransfer.singletonElement(input, binding).flowRefined()
            assertEquals(
                listOf(ValuePathSegment.Element) + input.valuePath.segments,
                transfer.target.valuePath.segments,
            )
            assertEquals(call.range, transfer.target.range)
        }
    }
}
