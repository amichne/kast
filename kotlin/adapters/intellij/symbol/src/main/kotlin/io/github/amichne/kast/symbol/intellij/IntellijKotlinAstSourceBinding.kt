package io.github.amichne.kast.symbol.intellij

import com.intellij.psi.impl.source.tree.CompositeElement
import com.intellij.psi.impl.source.tree.LeafPsiElement
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import java.io.IOException
import java.io.InputStream
import java.lang.management.ManagementFactory
import java.net.URISyntaxException
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile
import org.jetbrains.kotlin.KtNodeType
import org.jetbrains.kotlin.KtNodeTypes
import org.jetbrains.kotlin.parsing.KotlinCommonParserDefinition
import org.jetbrains.kotlin.parsing.KotlinParserDefinition

internal enum class KotlinAstSourceBinding {
    SUPPORTED,
    UNSUPPORTED,
    STARTUP_AGENT,
    HALTED,
}

/**
 * Compatibility witnesses under a trusted, semantically unmodified parser/platform runtime precondition. Archive bytes
 * do not attest arbitrary transformed definitions or absence of later agent attachment.
 */
internal object IntellijKotlinAstSourceBinding {
    private const val MAX_CLASS_BYTES = 65_536L
    private const val READ_CHUNK_BYTES = 1024
    private const val MAX_BOUND_CLASSES = 15

    private val loaderHashes =
        mapOf(
            "com.intellij.util.lang.UrlClassLoader" to
                "f6e0b96bc31f99ca9da28512d3535d662750e25dd599c4f8dd234b5a46f2de23",
            "com.intellij.util.lang.ClassPath" to "247e4ab0d9b34f486a2e9972660d87a6a851e5954612f6426836bb0ed34521d9",
            "com.intellij.util.lang.PathClassLoader" to
                "bc1ec6c7aa0ee2f36dbfc384a27bb5a8bdc1d1b73dd3aea4ba944f7f4bacfd84",
            "com.intellij.ide.plugins.cl.PluginClassLoader" to
                "0b6feafce2bb773e403e0d306922e6cd6e04311b4ba047d856ccddb3bda32680",
        )

    private data class Witness(val owner: Class<*>, val sha256: String)

    fun inspect(observe: () -> Boolean, observation: IntellijReadObservation): KotlinAstSourceBinding =
        inspect(observe, observation, KotlinAstParserVariant.BASE)

    fun inspect(
        observe: () -> Boolean,
        observation: IntellijReadObservation,
        parser: KotlinAstParserVariant,
    ): KotlinAstSourceBinding =
        try {
            inspectOrigins(observe, observation, parser)
        } catch (_: IOException) {
            KotlinAstSourceBinding.UNSUPPORTED
        } catch (_: URISyntaxException) {
            KotlinAstSourceBinding.UNSUPPORTED
        } catch (_: SecurityException) {
            KotlinAstSourceBinding.UNSUPPORTED
        } catch (_: ReflectiveOperationException) {
            KotlinAstSourceBinding.UNSUPPORTED
        }

    private fun inspectOrigins(
        observe: () -> Boolean,
        observation: IntellijReadObservation,
        parser: KotlinAstParserVariant,
    ): KotlinAstSourceBinding {
        if (!observe()) return KotlinAstSourceBinding.HALTED
        if (ManagementFactory.getRuntimeMXBean().inputArguments.any { it.startsWith("-javaagent:") })
            return KotlinAstSourceBinding.STARTUP_AGENT
        val pending = witnesses().toMutableList()
        if (parser == KotlinAstParserVariant.IDE_K2) {
            pending +=
                Witness(
                    Class.forName(
                        IntellijKotlinAstParserBinding.Qualified.IDE_K2_CLASS,
                        false,
                        KotlinParserDefinition::class.java.classLoader,
                    ),
                    "b63bd58b0258bc6e2c3629587e5e3c61249a3364370cecf315d5d1cd1b829ddb",
                )
        }
        val bound = linkedMapOf<Class<*>, Pair<Witness, IntellijClassArchiveOrigin>>()
        var position = 0
        while (position < pending.size) {
            if (!observe()) return KotlinAstSourceBinding.HALTED
            val witness = pending[position++]
            if (witness.owner in bound) continue
            if (bound.size >= MAX_BOUND_CLASSES) return KotlinAstSourceBinding.UNSUPPORTED
            val origin = IntellijClassArchiveOrigin.resolve(witness.owner) ?: return KotlinAstSourceBinding.UNSUPPORTED
            bound[witness.owner] = witness to origin
            for (loader in origin.loaderWitnesses) {
                val hash = loaderHashes[loader.name] ?: return KotlinAstSourceBinding.UNSUPPORTED
                pending += Witness(loader, hash)
            }
        }
        return inspectArchives(bound, observe, observation)
    }

    private fun inspectArchives(
        bound: Map<Class<*>, Pair<Witness, IntellijClassArchiveOrigin>>,
        observe: () -> Boolean,
        observation: IntellijReadObservation,
    ): KotlinAstSourceBinding {
        for ((origin, group) in bound.values.groupBy { it.second.archive }) {
            val result =
                inspectArchive(origin, observe) { jar ->
                    inspectGroup(jar, group.map { it.first }, observe, observation)
                }
            if (result != KotlinAstSourceBinding.SUPPORTED) return result
        }
        return KotlinAstSourceBinding.SUPPORTED
    }

    internal fun inspectArchive(
        origin: Path,
        observe: () -> Boolean,
        inspect: (JarFile) -> KotlinAstSourceBinding,
    ): KotlinAstSourceBinding {
        if (!observe()) return KotlinAstSourceBinding.HALTED
        return JarFile(origin.toFile()).use { jar ->
            // Base-entry hashes do not attest runtime-versioned definitions. None of the audited
            // SDK/Host witness archives is multi-release; other layouts retain the legacy visitor.
            if (jar.isMultiRelease) KotlinAstSourceBinding.UNSUPPORTED else inspect(jar)
        }
    }

    private fun inspectGroup(
        jar: JarFile,
        group: List<Witness>,
        observe: () -> Boolean,
        observation: IntellijReadObservation,
    ): KotlinAstSourceBinding {
        for (witness in group) {
            if (!observe()) return KotlinAstSourceBinding.HALTED
            val result = inspectWitness(jar, witness, observe, observation)
            if (result != KotlinAstSourceBinding.SUPPORTED) return result
        }
        return KotlinAstSourceBinding.SUPPORTED
    }

    private fun inspectWitness(
        jar: JarFile,
        witness: Witness,
        observe: () -> Boolean,
        observation: IntellijReadObservation,
    ): KotlinAstSourceBinding {
        val entry =
            jar.getJarEntry(witness.owner.name.replace('.', '/') + ".class")
                ?: return KotlinAstSourceBinding.UNSUPPORTED
        if (entry.size !in 0..MAX_CLASS_BYTES) return KotlinAstSourceBinding.UNSUPPORTED
        return jar.getInputStream(entry).use { input -> inspectBytes(input, witness.sha256, observe, observation) }
    }

    private fun inspectBytes(
        input: InputStream,
        expected: String,
        observe: () -> Boolean,
        observation: IntellijReadObservation,
    ): KotlinAstSourceBinding {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(READ_CHUNK_BYTES)
        var total = 0L
        while (true) {
            if (!observe()) return KotlinAstSourceBinding.HALTED
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > MAX_CLASS_BYTES) return KotlinAstSourceBinding.UNSUPPORTED
            observation.count(IntellijReadCounter.DECLARATION_AST_BINDING_BYTES_READ, amount = read)
            digest.update(buffer, 0, read)
        }
        return if (HexFormat.of().formatHex(digest.digest()) == expected) KotlinAstSourceBinding.SUPPORTED
        else KotlinAstSourceBinding.UNSUPPORTED
    }

    private fun witnesses(): List<Witness> {
        val loader = KtNodeTypes::class.java.classLoader
        return listOf(
            Witness(KtNodeTypes::class.java, "efc83d1d99803e4988cebf32ededa4c8a8333f54fee58ba212e0033f6f474118"),
            Witness(KtNodeType::class.java, "1dfc0d7127426601487a943a8d7410cd0ee1d84bb47c38c605fb99c1e8f259ec"),
            Witness(
                Class.forName("org.jetbrains.kotlin.KtStubBasedElementTypes", false, loader),
                "28e98ef48c73464e521dd16d8ed62ffcb32bb91b3bfdd27a3fc30dcd0cf533ef",
            ),
            Witness(
                KotlinCommonParserDefinition::class.java,
                "23c268404e6f1861b22b2fbd5d4b50e3223835e60c5353eec36e25e66ff3e7ab",
            ),
            Witness(
                KotlinParserDefinition::class.java,
                "16d2a497eaecbbabc79b738e23693c154ac17bea787e0bebea1dec0009987d92",
            ),
            Witness(
                Class.forName("org.jetbrains.kotlin.psi.impl.KotlinElementTypeProviderImpl", false, loader),
                "4b3c7ef6d4caba1c97ce1c4bf4c2ed97b118e2b38ed53b86ff8b026cb154ce26",
            ),
            Witness(
                Class.forName("org.jetbrains.kotlin.KotlinElementTypeProvider\$Companion", false, loader),
                "49146a2b20848991178857162e230833b09f5fd2801615df35d4c8d91e5a715e",
            ),
            Witness(CompositeElement::class.java, "380afc6a48d1417e61a9cd417c4aded2bf96bac8c99950550aaf1215a41cbede"),
            Witness(LeafPsiElement::class.java, "2cbb0c3c5bfec122bc92fa8664c9ec02fbfdab4044c4a779031ec649cc6ea19a"),
        )
    }
}
