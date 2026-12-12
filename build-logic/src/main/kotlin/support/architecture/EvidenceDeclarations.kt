package support.architecture

import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.metadata.KmClass
import kotlin.metadata.KmClassifier
import kotlin.metadata.KmFunction
import kotlin.metadata.KmType
import kotlin.metadata.Visibility
import kotlin.metadata.isNullable
import kotlin.metadata.isValue
import kotlin.metadata.jvm.KotlinClassMetadata
import kotlin.metadata.visibility

/** Read declaration types and codec annotations from the owner's bytes without loading a product class. */
internal data class EvidenceInspection(val codecs: Set<JvmMember>, val issues: List<String>)

internal object EvidenceDeclarations {
    private const val marker = "Lio/github/amichne/kast/evidence/read/EvidenceCodec;"

    fun inspect(files: Iterable<Path>): EvidenceInspection {
        val codecs = linkedSetOf<JvmMember>()
        val issues = mutableListOf<String>()
        val classes = linkedMapOf<String, KmClass>()
        for (file in files.sortedBy(Path::toString)) {
            try {
                val reader = ClassReader(Files.readAllBytes(file))
                val visitor = EvidenceClass(reader.className, codecs)
                reader.accept(visitor, ClassReader.SKIP_CODE or ClassReader.SKIP_FRAMES or ClassReader.SKIP_DEBUG)
                val type = visitor.declaration() ?: continue
                require(classes.put(type.name, type) == null) { "Duplicate evidence class" }
            } catch (_: IOException) {
                issues += "Unreadable evidence class $file"
            } catch (_: IllegalArgumentException) {
                issues += "Invalid evidence metadata in $file"
            } catch (_: ClassCastException) {
                issues += "Malformed evidence metadata in $file"
            } catch (_: IndexOutOfBoundsException) {
                issues += "Malformed evidence class $file"
            }
        }
        issues += EvidenceTypes.issues(classes)
        return EvidenceInspection(codecs, issues)
    }

    private class EvidenceClass(
        private val owner: String,
        private val codecs: MutableSet<JvmMember>,
    ) : ClassVisitor(Opcodes.ASM9) {
        private var header: MetadataHeader? = null

        override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? =
            if (descriptor == "Lkotlin/Metadata;") MetadataHeader().also { header = it } else null

        override fun visitMethod(
            access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?,
        ): MethodVisitor = object : MethodVisitor(Opcodes.ASM9) {
            override fun visitAnnotation(annotation: String, visible: Boolean): AnnotationVisitor? {
                if (annotation == marker) codecs += JvmMember.of(owner, name, descriptor)
                return null
            }
        }

        fun declaration(): KmClass? {
            val metadata = header?.metadata() ?: return null
            if (metadata.kind != KotlinClassMetadata.CLASS_KIND) return null
            val declaration = KotlinClassMetadata.readStrict(metadata) as KotlinClassMetadata.Class
            return declaration.kmClass
        }
    }
}

private class MetadataHeader : AnnotationVisitor(Opcodes.ASM9) {
    private var kind = 1
    private var version = intArrayOf()
    private val data = mutableListOf<String>()
    private val strings = mutableListOf<String>()
    private var flags = 0
    private var extra = ""
    private var packageName = ""

    override fun visit(name: String?, value: Any) {
        when (name) {
            "k" -> kind = value as Int
            "mv" -> version = value as IntArray
            "xi" -> flags = value as Int
            "xs" -> extra = value as String
            "pn" -> packageName = value as String
        }
    }

    override fun visitArray(name: String?): AnnotationVisitor? {
        val values = when (name) {
            "d1" -> data
            "d2" -> strings
            else -> return null
        }
        return object : AnnotationVisitor(Opcodes.ASM9) {
            override fun visit(name: String?, value: Any) {
                values.add(value as String)
            }
        }
    }

    fun metadata() = Metadata(
        kind = kind, metadataVersion = version, data1 = data.toTypedArray(), data2 = strings.toTypedArray(),
        extraInt = flags, extraString = extra, packageName = packageName,
    )
}

private object EvidenceTypes {
    private const val product = "io/github/amichne/kast/"
    // Inspect the Kotlin declaration, including inferred types, instead of unboxed JVM descriptors.
    private val primitives = setOf(
        "kotlin/Boolean", "kotlin/Byte", "kotlin/Short", "kotlin/Int", "kotlin/Long",
        "kotlin/Float", "kotlin/Double", "kotlin/Char", "kotlin/String", "kotlin/ByteArray",
        "kotlin/UByte", "kotlin/UShort", "kotlin/UInt", "kotlin/ULong", "java/util/UUID",
        "kotlin/Number", "kotlin/CharSequence", "kotlin/CharArray", "kotlin/IntArray", "kotlin/LongArray",
    )
    private val fundamentals = setOf(
        "evidence/read/NormalizedReadRoot", "source/contract/SourceSelectorToken",
        "workspace/contract/IdeReadEpochRevision", "workspace/contract/IdeReadHostLifetime",
        "change/contract/ChangePlanningEvidenceProjection",
        "kernel/EvidenceGeneration", "workspace/contract/SemanticReadRevisionKey",
        "evidence/read/GenerationField", "evidence/read/PositiveGeneration", "evidence/read/CanonicalMaterial",
    )

    // Existing live identities and validated document spellings predate the publication boundary.
    // Neither publications nor revision keys have an exception for their representation.
    private val documentProperties = mapOf(
        "evidence/read/NormalizedReadRoot.spelling" to "kotlin/String",
        "source/contract/SourceSelectorToken.value" to "kotlin/String",
        "workspace/contract/IdeReadEpochRevision.value" to "kotlin/Long",
        "workspace/contract/IdeReadHostLifetime.value" to "java/util/UUID",
    )
    private val approved = documentProperties + mapOf(
        "workspace/contract/IdeReadEpochRevision.Companion.parse value" to "kotlin/Long",
        "workspace/contract/IdeReadHostLifetime.Companion.fromBoundary value" to "java/util/UUID",
        "workspace/contract/SemanticReadRevisionKey.Companion.live version" to "kotlin/Int",
        "workspace/contract/SemanticReadRevisionKey.length" to "kotlin/Int",
        "source/contract/SourceSelectorToken.Companion.frame hierarchy[0]" to "kotlin/String",
        "source/contract/SourceSelectorToken.Companion.parse raw" to "kotlin/String",
        "change/contract/ChangePlanningEvidenceProjection.Companion.diagnostics filesAndFacts" to "kotlin/String",
        "change/contract/ChangePlanningEvidenceProjection.Companion.page header" to "kotlin/String",
        "change/contract/ChangePlanningEvidenceProjection.isBlank return" to "kotlin/Boolean",
        "evidence/read/PositiveGeneration.matches return" to "kotlin/Boolean",
        "evidence/read/CanonicalMaterial.length" to "kotlin/Int",
        "evidence/read/CanonicalMaterial.projectedJsonTextBytes return" to "kotlin/Long",
        "evidence/read/CanonicalMaterial.utf8Size return" to "kotlin/Long",
        "evidence/read/CanonicalMaterial.sha256 return" to "kotlin/ByteArray",
        "evidence/read/CanonicalMaterial.sha256Hex return" to "kotlin/String",
    )

    fun issues(classes: Map<String, KmClass>): List<String> = buildList {
        for (name in fundamentals) {
            if (classes[product + name]?.isValue != true) add("Missing evidence value class $name")
        }
        for (type in classes.values.filter { it.isValue }) {
            val name = type.name
            if (type.constructors.any { it.visibility != Visibility.PRIVATE }) add("Open construction $name")
            val state = type.inlineClassUnderlyingPropertyName
            val field = type.properties.singleOrNull { it.name == state }
            val reviewed = "$name.$state".removePrefix(product) in documentProperties
            if (!reviewed && field?.visibility != Visibility.PRIVATE) add("Open storage $name.$state")
            checkMembers(type)
            val companion = type.companionObject ?: continue
            val holder = classes["$name.$companion"]
            if (holder == null) add("Missing companion metadata $name") else checkMembers(holder)
        }
    }

    private fun MutableList<String>.checkMembers(type: KmClass) {
        for (property in type.properties) {
            if (!property.visibility.exported()) continue
            val field = "${type.name}.${property.name}"
            checkType(field, property.returnType)
            property.receiverParameterType?.let { checkType("$field receiver", it) }
        }
        for (method in type.functions) {
            if (!method.visibility.exported()) continue
            val member = "${type.name}.${method.name}"
            if (!standardResult(type, method)) checkType("$member return", method.returnType)
            method.receiverParameterType?.let { checkType("$member receiver", it) }
            method.valueParameters.forEach { parameter ->
                val equality = method.name == "equals" && standardResult(type, method)
                if (!equality) checkType("$member ${parameter.name}", parameter.type)
            }
            method.typeParameters.forEach { parameter ->
                parameter.upperBounds.forEach { checkType("$member bound ${parameter.name}", it) }
            }
        }
    }

    private fun standardResult(type: KmClass, function: KmFunction): Boolean {
        if (function.receiverParameterType != null || function.returnType.isNullable) return false
        val parameters = function.valueParameters.map { it.type.className() }
        val result = function.returnType.className()
        return when (function.name) {
            "equals" -> parameters == listOf("kotlin/Any") && result == "kotlin/Boolean"
            "compareTo" -> parameters == listOf(type.name) && result == "kotlin/Int"
            "hashCode" -> parameters.isEmpty() && result == "kotlin/Int"
            "toString" -> parameters.isEmpty() && result == "kotlin/String"
            else -> false
        }
    }

    private fun Visibility.exported(): Boolean = this == Visibility.PUBLIC || this == Visibility.PROTECTED
    private fun KmType.className() = (classifier as? KmClassifier.Class)?.name

    private fun MutableList<String>.checkType(slot: String, type: KmType) {
        val name = type.className()
        if (type.isNullable || type.flexibleTypeUpperBound != null) add("Nullable $slot")
        if (name in primitives && approved[slot.removePrefix(product)] != name) add("Scalar $slot $name")
        type.arguments.forEachIndexed { index, argument ->
            val nested = argument.type
            if (nested == null) add("Star projection $slot[$index]") else checkType("$slot[$index]", nested)
        }
    }
}
