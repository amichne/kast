package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.QueryCallbackBindingDocument

internal fun QueryCallbackBindingDocument.DeclaredInvoker.declaredInvokerWire(): QueryCallbackBindingWireDocument =
    QueryCallbackBindingWireDocument.DeclaredInvoker(
        basis,
        occurrence.callbackWire(),
        owner.callbackWire(),
        target.callbackWire(),
        position.value,
        rule,
        invoker.callbackWire(),
    )

internal fun QueryCallbackBindingWireDocument.DeclaredInvoker.declaredInvokerDocument():
    WireDocumentConversion<QueryCallbackBindingDocument> =
    combineConverted(occurrence.toContract(), owner.toContract(), target.toContract()) { occurrence, owner, target ->
            Triple(occurrence, owner, target)
        }
        .flatMapConverted { (occurrence, owner, target) ->
            combineConverted(ProtocolOffset.parse(position).toWireDocumentConversion(), invoker.toContract()) {
                position,
                invoker ->
                QueryCallbackBindingDocument.DeclaredInvoker(basis, occurrence, owner, target, position, rule, invoker)
            }
        }
