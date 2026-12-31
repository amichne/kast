package io.github.amichne.kast.cli.effects

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Authors validate against the published copies, so each one must hold the bytes that its serializer generates. */
class DeclaredEffectSetSchemasTest {
    @Test
    fun `each published schema is the current output of its serializer`() {
        for (published in DeclaredEffectSetSchemas.Published.entries) {
            assertEquals(
                DeclaredEffectSetSchemas.render(published),
                Files.readString(Path.of("../../../docs/public/schemas/${published.file}")),
                "${published.file} is stale; run `mise run generated --write declared-effect-schemas`",
            )
        }
    }
}
