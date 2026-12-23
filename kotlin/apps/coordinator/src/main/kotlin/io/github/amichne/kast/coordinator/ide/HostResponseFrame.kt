package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.ReadLimits
import java.io.DataInputStream

/** Existing wire framing, with only its input stream and evidence sink supplied by the effect owner. */
internal fun readHostResponse(
    input: DataInputStream,
    limits: ReadLimits,
    observer: HostResponseObserver,
    decode: (ByteArray) -> HostDecodedResponse,
): HostExchange {
    val limit = limits[ReadLimitParameter.HOST_RESPONSE_BYTES]
    val size = input.readInt()
    val frame =
        when {
            size < 1 -> HostResponseFrameOutcome.NONPOSITIVE
            size > limit.value -> HostResponseFrameOutcome.OVER_LIMIT
            else -> HostResponseFrameOutcome.ADMITTED
        }
    observer.record(HostResponseEvidence.Frame(size, limit.value, frame))
    if (frame != HostResponseFrameOutcome.ADMITTED) return HostExchange.Rejected(HostFailure.RESPONSE_REJECTED)
    val bytes = input.readNBytes(size)
    val body = if (bytes.size == size) HostResponseBodyOutcome.DRAINED else HostResponseBodyOutcome.TRUNCATED
    observer.record(HostResponseEvidence.Body(size, bytes.size, body))
    if (body == HostResponseBodyOutcome.TRUNCATED) return HostExchange.Rejected(HostFailure.RESPONSE_REJECTED)
    val decoded = decode(bytes)
    observer.record(decoded.evidence)
    return decoded.exchange
}
