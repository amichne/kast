package support.architecture

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** One operation of a read contract interface, or one constructor of a class in those modules. */
internal data class SourceReadMember(val member: JvmMember, val signature: String) {
    fun mentions(type: String): Boolean = "L$type;" in member.descriptor.value || "L$type;" in signature
}

/** How a read operation states that its evidence sources were imported. */
internal enum class SourceReadEvidence {
    /** The operation takes the proof: no caller can start it without a coverage check. */
    PROOF_PARAMETER,

    /** The operation is a coverage check: it answers with the proof or with the roots that are not imported. */
    COVERAGE_CHECK,

    /** Each constructor of the named result classes takes the proof. */
    PROOF_IN_RESULT,

    /** The operation reads only through the named operations, which carry the proof. */
    COVERED_BY,

    /**
     * Reviewed: the operation reads one source that its request names, enumerates none and proves no absence. An
     * operation that reports that a compiler finds nothing wrong is not one: any source of the workspace can decide it.
     */
    NAMED_SOURCE,

    /** Reviewed: the operation reads no workspace source. */
    NO_SOURCE,
}

/**
 * The closed list of read operations and the one place that creates the proof of imported source roots.
 *
 * A read operation is a method of an interface that is not sealed, in a read contract module. Each one
 * needs a row in `config/kotlin/source-reads.tsv`. The rows that claim a proof are checked against the bytecode.
 * The two reviewed kinds are claims that a person checks when the row changes.
 */
internal class SourceReadProofs(
    private val operations: Set<SourceReadMember>,
    private val constructors: Map<JvmClassName, List<SourceReadMember>>,
) {
    private val mints = linkedSetOf<String>()

    fun record(module: ModuleId, caller: JvmMember, target: JvmMember) {
        if (target.owner.internalName != MINT_OWNER || target.name.value != MINT_METHOD) return
        mints += "${module.projectPath}\t${caller.owner.internalName}"
    }

    fun issues(declarations: List<String>): List<String> {
        if (declarations.firstOrNull() != HEADER) return listOf("Missing source read header")
        val lines = declarations.drop(1)
        val parsed = lines.map(RowSyntax::parse)
        val malformed = parsed.filterIsInstance<RowSyntax.Malformed>()
        if (malformed.isNotEmpty()) return malformed.map { "Malformed source read row ${it.line}" }
        val rows = parsed.filterIsInstance<RowSyntax.Parsed>().map { it.row }
        val observed = operations.associateBy { it.member.identity() }
        val declared = rows.associateBy { it.identity }
        return buildList {
            if (lines.sorted().distinct() != lines) add("Source read rows must be sorted and unique")
            for (use in (mints - MINT_CALLER).sorted()) add("Unauthorized proof of imported source roots in $use")
            if (operations.isNotEmpty() && MINT_CALLER !in mints) add("No coverage check creates the proof")
            for (identity in (observed.keys - declared.keys).sorted()) add("Read operation without evidence $identity")
            for (identity in (declared.keys - observed.keys).sorted()) add("Unused source read row $identity")
            for (row in rows) {
                val operation = observed[row.identity] ?: continue
                addAll(row.issues(operation, rows))
            }
        }
    }

    private fun Row.issues(operation: SourceReadMember, rows: List<Row>): List<String> = buildList {
        val takesProof = "L$PROOF;" in operation.member.descriptor.value
        if (takesProof != (evidence == SourceReadEvidence.PROOF_PARAMETER)) add("Proof parameter mismatch $identity")
        when (evidence) {
            SourceReadEvidence.PROOF_PARAMETER, SourceReadEvidence.NAMED_SOURCE, SourceReadEvidence.NO_SOURCE ->
                if (holders.isNotEmpty()) add("Unexpected holder $identity")
            SourceReadEvidence.COVERAGE_CHECK -> {
                if (holders.isEmpty()) add("Missing coverage result $identity")
                for (holder in holders) {
                    if (!operation.mentions(holder.outer())) add("Coverage result $holder is not returned by $identity")
                    addAll(proofIssues(holder))
                }
            }
            SourceReadEvidence.PROOF_IN_RESULT -> {
                if (holders.isEmpty()) add("Missing proof holder $identity")
                for (holder in holders) {
                    if (!operation.mentions(holder.outer())) add("Proof holder $holder is not returned by $identity")
                    addAll(proofIssues(holder))
                }
            }
            SourceReadEvidence.COVERED_BY -> {
                if (holders.isEmpty()) add("Missing covering operation $identity")
                val proven = setOf(SourceReadEvidence.PROOF_PARAMETER, SourceReadEvidence.PROOF_IN_RESULT)
                for (holder in holders) {
                    if (rows.none { it.owner == holder && it.evidence in proven }) {
                        add("Covering operation $holder of $identity carries no proof")
                    }
                }
            }
        }
    }

    private fun proofIssues(holder: String): List<String> {
        val declared = constructors[JvmClassName(holder)].orEmpty()
        if (declared.isEmpty()) return listOf("Unknown proof holder $holder")
        return declared.filterNot { it.mentions(PROOF) }
            .map { "Constructor of $holder takes no proof ${it.member.descriptor.value}" }
    }

    private fun String.outer(): String = substringBefore('$')

    private data class Row(
        val owner: String,
        val method: String,
        val descriptor: String,
        val evidence: SourceReadEvidence,
        val holders: List<String>,
    ) {
        val identity = "$owner\t$method\t$descriptor"
    }

    private sealed interface RowSyntax {
        data class Parsed(val row: Row) : RowSyntax

        data class Malformed(val line: String) : RowSyntax

        companion object {
            fun parse(line: String): RowSyntax {
                val fields = line.split('\t')
                if (fields.size != 5) return Malformed(line)
                val evidence = SourceReadEvidence.entries.filter { it.name == fields[3] }
                if (evidence.size != 1) return Malformed(line)
                val holders = if (fields[4] == NO_HOLDER) emptyList() else fields[4].split(',')
                return Parsed(Row(fields[0], fields[1], fields[2], evidence.single(), holders))
            }
        }
    }

    companion object {
        const val HEADER = "operation\tmethod\tdescriptor\tevidence\tholders"
        const val NO_HOLDER = "-"
        const val PROOF = "io/github/amichne/kast/workspace/contract/ImportedSourceRoots"
        private const val MINT_OWNER = "$PROOF\$Companion"
        private const val MINT_METHOD = "observed"

        /** The coverage check of the IntelliJ symbol adapter is the only code that may create the proof. */
        const val MINT_CALLER = ":symbol:intellij\tio/github/amichne/kast/symbol/intellij/ProjectBoundSourceRootCoverageKt"

        /** The modules that own the contracts of semantic reads. The workspace contract owns the proof type. */
        val READ_CONTRACTS = listOf(
            ModuleId.SYMBOL_CONTRACT, ModuleId.SOURCE_CONTRACT, ModuleId.RELATION_CONTRACT,
            ModuleId.TRAVERSAL_CONTRACT, ModuleId.DIAGNOSTIC_CONTRACT, ModuleId.QUERY_CONTRACT,
        )

        /** A recorder for a scan that checks no read contract. */
        fun none() = SourceReadProofs(emptySet(), emptyMap())

        fun JvmMember.identity() = "${owner.internalName}\t${name.value}\t${descriptor.value}"

        /** Reads the operations and constructors from the class files of the read contract modules. */
        fun inspect(files: Iterable<Path>): SourceReadInspection {
            val operations = linkedSetOf<SourceReadMember>()
            val constructors = linkedMapOf<JvmClassName, MutableList<SourceReadMember>>()
            val issues = mutableListOf<String>()
            for (file in files.sortedBy(Path::toString)) {
                try {
                    val reader = ClassReader(Files.readAllBytes(file))
                    val flags = ClassReader.SKIP_CODE or ClassReader.SKIP_FRAMES or ClassReader.SKIP_DEBUG
                    reader.accept(ReadContractClass(operations, constructors), flags)
                } catch (_: IOException) {
                    issues += "Unreadable read contract class $file"
                } catch (_: IllegalArgumentException) {
                    issues += "Malformed read contract class $file"
                } catch (_: IndexOutOfBoundsException) {
                    issues += "Malformed read contract class $file"
                }
            }
            return SourceReadInspection(SourceReadProofs(operations, constructors), issues)
        }
    }
}

internal data class SourceReadInspection(val proofs: SourceReadProofs, val issues: List<String>)

private class ReadContractClass(
    private val operations: MutableSet<SourceReadMember>,
    private val constructors: MutableMap<JvmClassName, MutableList<SourceReadMember>>,
) : ClassVisitor(Opcodes.ASM9) {
    private lateinit var owner: String
    private var isInterface = false
    private var isSealed = false
    private val declaredMethods = mutableListOf<SourceReadMember>()

    override fun visit(
        version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?,
    ) {
        owner = name
        isInterface = access and Opcodes.ACC_INTERFACE != 0 && access and Opcodes.ACC_ANNOTATION == 0
    }

    override fun visitPermittedSubclass(permittedSubclass: String) {
        isSealed = true
    }

    override fun visitMethod(
        access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?,
    ): MethodVisitor? {
        val member = SourceReadMember(JvmMember.of(owner, name, descriptor), signature.orEmpty())
        // A synthetic constructor only forwards to a declared one.
        val declared = access and Opcodes.ACC_SYNTHETIC == 0
        if (name == "<init>" && declared) constructors.getOrPut(JvmClassName(owner)) { mutableListOf() } += member
        // A default body is still an operation that an adapter can replace.
        val hidden = Opcodes.ACC_STATIC or Opcodes.ACC_SYNTHETIC or Opcodes.ACC_PRIVATE
        if (isInterface && access and hidden == 0) declaredMethods += member
        return null
    }

    override fun visitEnd() {
        if (!isSealed) operations += declaredMethods
    }
}
