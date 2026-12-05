package support.architecture

import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

/**
 * The compiler-owned placement of one class file: where its code sits in source.
 *
 * Lambda, anonymous, local, and inlined-copy classes carry an `EnclosingMethod` attribute; the
 * compiler names them, so their identity is not source identity. A synthetic member class such
 * as `$WhenMappings` has only its `InnerClasses` outer class.
 */
internal sealed interface JvmClassPlacement {
    data object Declared : JvmClassPlacement

    data class Enclosed(val member: JvmMember) : JvmClassPlacement

    data class SyntheticMember(val outer: JvmClassName) : JvmClassPlacement
}

/** Bytecode facts about one class that place its members in their declaring source member. */
internal data class JvmClassEnclosure(
    val owner: JvmClassName,
    val placement: JvmClassPlacement,
    /** Each compiler-synthesized method body, such as an `invokedynamic` lambda, and the one member that links it. */
    val syntheticBodies: Map<JvmMember, JvmMember>,
)

internal sealed interface JvmSourceAttributionOutcome {
    data class Established(val attribution: JvmSourceAttribution) : JvmSourceAttributionOutcome

    data class Cyclic(val owners: Set<JvmClassName>) : JvmSourceAttributionOutcome
}

/**
 * Maps a compiled caller to the source member that declares its code, so effect allowances
 * depend on source declarations and not on the class and method names a compiler synthesizes.
 */
internal class JvmSourceAttribution private constructor(
    private val enclosures: Map<JvmClassName, JvmClassEnclosure>,
) {
    /**
     * Proof transition: `compiled JvmMember -> declaring source JvmMember`.
     *
     * Follows `EnclosingMethod`, synthetic `InnerClasses`, and same-class `invokedynamic` body
     * links until it reaches a member of a declared class. A member of a declared class that no
     * compiler link places elsewhere is its own source member.
     */
    fun declaringMember(compiled: JvmMember): JvmMember =
        generateSequence(compiled, ::next).last()

    private fun next(member: JvmMember): JvmMember? {
        val enclosure = enclosures[member.owner] ?: return null
        return when (val placement = enclosure.placement) {
            is JvmClassPlacement.Enclosed -> placement.member
            is JvmClassPlacement.SyntheticMember -> classMember(placement.outer)
            JvmClassPlacement.Declared -> enclosure.syntheticBodies[member]
        }
    }

    companion object {
        /**
         * Proof transition: `Iterable<JvmClassEnclosure> -> JvmSourceAttributionOutcome`.
         *
         * Establishes that every compiler link chain ends at a source member.
         * [JvmSourceAttributionOutcome.Cyclic] is the closed failure for link chains that return
         * to a class or synthetic body they already passed.
         */
        fun establish(classes: Iterable<JvmClassEnclosure>): JvmSourceAttributionOutcome {
            val enclosures = classes.associateBy(JvmClassEnclosure::owner)
            val attribution = JvmSourceAttribution(enclosures)
            val starts = enclosures.values.flatMap { listOf(classMember(it.owner)) + it.syntheticBodies.keys }
            val cyclic = starts.filterNot(attribution::terminates).mapTo(sortedSetOf(compareBy(JvmClassName::internalName))) { it.owner }
            return if (cyclic.isEmpty()) {
                JvmSourceAttributionOutcome.Established(attribution)
            } else {
                JvmSourceAttributionOutcome.Cyclic(cyclic)
            }
        }

        private fun classMember(owner: JvmClassName): JvmMember =
            JvmMember(owner, JvmMemberName(CLASS_MEMBER), JvmDescriptor(""))

        private const val CLASS_MEMBER = "<class>"
    }

    private fun terminates(start: JvmMember): Boolean {
        val passed = mutableSetOf<JvmMember>()
        var current: JvmMember? = start
        while (current != null) {
            if (!passed.add(current)) return false
            current = next(current)
        }
        return true
    }
}

/** Reads the [JvmClassEnclosure] of one class; raw ASM values stay inside this visitor. */
internal class JvmClassEnclosureVisitor : ClassVisitor(Opcodes.ASM9) {
    private lateinit var owner: String
    private var syntheticClass = false
    private var enclosingMember: JvmMember? = null
    private var syntheticOuter: String? = null
    private val syntheticMethods = mutableSetOf<JvmMember>()
    private val bodyLinks = mutableMapOf<JvmMember, MutableSet<JvmMember>>()

    override fun visit(
        version: Int,
        access: Int,
        name: String,
        signature: String?,
        superName: String?,
        interfaces: Array<out String>?,
    ) {
        owner = name
        syntheticClass = access and Opcodes.ACC_SYNTHETIC != 0
    }

    override fun visitOuterClass(owner: String, name: String?, descriptor: String?) {
        enclosingMember = if (name == null || descriptor == null) {
            JvmMember.of(owner, "<class>", "")
        } else {
            JvmMember.of(owner, name, descriptor)
        }
    }

    override fun visitInnerClass(name: String, outerName: String?, innerName: String?, access: Int) {
        if (name == owner && outerName != null && (syntheticClass || access and Opcodes.ACC_SYNTHETIC != 0)) {
            syntheticOuter = outerName
        }
    }

    override fun visitMethod(
        access: Int,
        name: String,
        descriptor: String,
        signature: String?,
        exceptions: Array<out String>?,
    ): MethodVisitor {
        val member = JvmMember.of(owner, name, descriptor)
        if (access and Opcodes.ACC_SYNTHETIC != 0) syntheticMethods += member
        return object : MethodVisitor(Opcodes.ASM9) {
            override fun visitInvokeDynamicInsn(
                name: String,
                descriptor: String,
                bootstrapMethodHandle: Handle,
                vararg bootstrapMethodArguments: Any,
            ) {
                bootstrapMethodArguments.filterIsInstance<Handle>()
                    .filter { it.owner == owner }
                    .forEach { body ->
                        bodyLinks.getOrPut(JvmMember.of(body.owner, body.name, body.desc)) { mutableSetOf() } += member
                    }
            }
        }
    }

    /** The enclosure read so far; call after [org.objectweb.asm.ClassReader.accept] returns. */
    fun enclosure(): JvmClassEnclosure = JvmClassEnclosure(
        owner = JvmClassName(owner),
        placement = enclosingMember?.let(JvmClassPlacement::Enclosed)
            ?: syntheticOuter?.let { JvmClassPlacement.SyntheticMember(JvmClassName(it)) }
            ?: JvmClassPlacement.Declared,
        // A body linked from several members has no single source member; it stays its own.
        syntheticBodies = bodyLinks
            .filterKeys(syntheticMethods::contains)
            .filterValues { it.size == 1 }
            .mapValues { (_, linkers) -> linkers.single() },
    )
}

/**
 * Proof transition: `JvmClassName -> Boolean` over compiler naming.
 *
 * True when a binary class name has a segment only a compiler writes: a numbered anonymous or
 * lambda class (`$1`), a lambda class (`$lambda`), or an inlined copy (`$$inlined`). An effect
 * allowance must name the declaring source class; [JvmSourceAttribution] attributes such classes.
 */
internal fun JvmClassName.isCompilerSynthesized(): Boolean =
    internalName.substringAfterLast('/').split('$').drop(1).any { segment ->
        segment.isEmpty() || segment.all(Char::isDigit) || segment.startsWith("lambda")
    }
