@file:OptIn(ExperimentalSerializationApi::class)

package io.github.amichne.kast.cli.wire

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementDescriptors

/** A schema version, or another number that Go and the JVM must agree on. */
internal data class GoNumber(val name: String, val value: Int)

/** An environment variable that Go reads or sets, under the name that the configuration catalogue owns. */
internal data class GoVariable(val name: String, val key: String)

/** One JSON document. The process that writes it decides which fields a reader can rely on. */
internal sealed interface GoContract {
    val root: SerialDescriptor
    val views: List<GoView>

    /** The JVM writes each field, so a field with a default is a contradiction, and each Go field holds a value. */
    data class JvmWrites(override val root: SerialDescriptor, override val views: List<GoView>) : GoContract

    /** Go writes the document, so Kotlin's defaults are optional, and a Go constructor requires every other field. */
    data class GoWrites(override val root: SerialDescriptor, override val views: List<GoView>) : GoContract
}

/** Some top-level fields of a document, for a Go reader that can meet the document of another build. */
internal data class GoView(val suffix: String, val fields: Set<String>)

/** The Go source that declares [contracts]. An unsupported shape stops the build that generates it. */
internal fun emitGo(
    numbers: List<GoNumber>,
    contracts: List<GoContract>,
    variables: List<GoVariable> = emptyList(),
): String {
    // Two documents can hold one type. Its declarations are then equal, and a different one with its name collides.
    val sections =
        contracts.flatMap { contract -> contract.root.reachable().flatMap { it.declare(contract) } }.distinct()
    val names = sections.map { it.name } + numbers.map { it.name } + variables.map { it.name }
    val roots = contracts.map { it.root.serialName }
    val collisions = repeated(names) + repeated(roots)
    check(collisions.isEmpty()) { "GO_NAME_COLLISION: $collisions" }
    val constants =
        listOf(
            numbers.map { listOf(it.name, "= ${it.value}") },
            variables.map { listOf(it.name, "= \"${it.key}\"") },
        )
    val blocks = constants.filter { it.isNotEmpty() }.map { "const (\n${aligned(it)})\n" }
    return listOf(HEADER).plus(blocks).plus(sections.map { it.text }).joinToString("\n")
}

private fun repeated(names: List<String>): Set<String> =
    names.groupingBy { it }.eachCount().filterValues { it > 1 }.keys

private const val HEADER =
    "// Code generated from the Kotlin serializers by GoContracts.kt. DO NOT EDIT.\n" +
        "// Regenerate with `mise run generated --write go-contracts`.\n\n" +
        "// Package wire holds each JSON shape that Go shares with the JVM.\n" +
        "// The Kotlin declaration documents its fields.\n" +
        "package wire\n"

private data class GoDeclaration(val name: String, val text: String)

private data class GoField(val json: String, val descriptor: SerialDescriptor, val optional: Boolean) {
    val name = json.replaceFirstChar(Char::uppercase)
    val text = descriptor.kind == PrimitiveKind.STRING
}

private fun SerialDescriptor.fields(): List<GoField> =
    (0 until elementsCount).map {
        val descriptor = getElementDescriptor(it)
        GoField(getElementName(it), descriptor, isElementOptional(it) || descriptor.isNullable)
    }

private fun SerialDescriptor.shortName(): String = serialName.removeSuffix("?").substringAfterLast('.')

/** Each named type of the document once, in declaration order. [goType] rejects a shape that this does not enter. */
private fun SerialDescriptor.reachable(): List<SerialDescriptor> {
    val found = linkedMapOf<String, SerialDescriptor>()
    fun visit(descriptor: SerialDescriptor) {
        val named = descriptor.isInline || descriptor.kind == StructureKind.CLASS || descriptor.kind == SerialKind.ENUM
        val container = descriptor.kind == StructureKind.LIST || descriptor.kind == StructureKind.MAP
        val first = named && found.putIfAbsent(descriptor.serialName.removeSuffix("?"), descriptor) == null
        val holder = first && descriptor.kind != SerialKind.ENUM
        if (holder || container) descriptor.elementDescriptors.forEach(::visit)
    }
    visit(this)
    return found.values.toList()
}

private fun SerialDescriptor.goType(): String =
    if (isInline || kind == StructureKind.CLASS || kind == SerialKind.ENUM) shortName()
    else
        when (kind) {
            StructureKind.LIST -> "[]" + getElementDescriptor(0).goType()
            StructureKind.MAP -> "map[${getElementDescriptor(0).goType()}]${getElementDescriptor(1).goType()}"
            PrimitiveKind.STRING -> "string"
            PrimitiveKind.INT -> "int"
            PrimitiveKind.LONG -> "int64"
            PrimitiveKind.BOOLEAN -> "bool"
            else -> error("OPEN_CONTRACT: $serialName has no closed Go type")
        }

private fun SerialDescriptor.declare(contract: GoContract): List<GoDeclaration> =
    if (isInline) listOf(GoDeclaration(shortName(), "type ${shortName()} ${getElementDescriptor(0).goType()}\n"))
    else if (kind == SerialKind.ENUM) listOf(declareEnum())
    else
        when (contract) {
            is GoContract.JvmWrites -> declareRead()
            is GoContract.GoWrites -> declareWritten()
        } + if (serialName == contract.root.serialName) contract.views.map(::declareView) else emptyList()

/** Go has no closed set, so each value is a typed constant. A Go reader still rejects a value that it does not name. */
private fun SerialDescriptor.declareEnum(): GoDeclaration {
    val name = shortName()
    val rows =
        (0 until elementsCount).map { index ->
            val value = getElementName(index)
            val words = value.split('_', '-').joinToString("") { it.lowercase().replaceFirstChar(Char::uppercase) }
            listOf(name + words, name, "= \"$value\"")
        }
    return GoDeclaration(name, "type $name string\n\nconst (\n${aligned(rows)})\n")
}

private fun SerialDescriptor.declareRead(): List<GoDeclaration> {
    val fields = fields()
    fields.forEach { check(!it.optional) { "OMITTED_FIELD: $serialName.${it.json} can be absent; give it a value" } }
    return listOf(struct(shortName(), fields))
}

private fun SerialDescriptor.declareView(view: GoView): GoDeclaration {
    val selected = fields().filter { it.json in view.fields }
    val unknown = view.fields - selected.map { it.json }.toSet()
    check(unknown.isEmpty()) { "UNKNOWN_FIELD: $serialName has no $unknown" }
    return struct(shortName() + view.suffix, selected)
}

private fun struct(name: String, fields: List<GoField>): GoDeclaration {
    val rows = fields.map {
        val type = it.descriptor.goType()
        if (it.optional) listOf(it.name, "*$type", "`json:\"${it.json},omitempty\"`")
        else listOf(it.name, type, "`json:\"${it.json}\"`")
    }
    return GoDeclaration(name, "type $name struct {\n${aligned(rows)}}\n")
}

/**
 * Go permits a struct literal without a required field. The constructor does not. It also gives each text argument a
 * type of its own, so two paths cannot change places.
 */
private fun SerialDescriptor.declareWritten(): List<GoDeclaration> {
    val name = shortName()
    val fields = fields()
    val required = fields.filterNot { it.optional }
    if (required.isEmpty()) return listOf(struct(name, fields))
    val texts = required.filter { it.text }.map { GoDeclaration(name + it.name, "type $name${it.name} string\n") }
    val parameters =
        required.joinToString("") {
            val type = if (it.text) name + it.name else it.descriptor.goType()
            "\t${it.json} $type,\n"
        }
    val values = required.map { listOf("${it.name}:", (if (it.text) "string(${it.json})" else it.json) + ",") }
    val constructor =
        "// New$name takes each field that a reader requires.\n" +
            "func New$name(\n$parameters) $name {\n\treturn $name{\n${aligned(values, indent = "\t\t")}\t}\n}\n"
    return listOf(struct(name, fields)) + texts + GoDeclaration("New$name", constructor)
}

/** gofmt's layout for adjacent lines: each column but the last is as wide as its longest cell. */
private fun aligned(rows: List<List<String>>, indent: String = "\t"): String {
    val widths = rows.first().indices.map { column -> rows.maxOf { it[column].length } }
    return rows.joinToString("") { row ->
        val cells = row.dropLast(1).zip(widths, String::padEnd) + row.last()
        indent + cells.joinToString(" ") + "\n"
    }
}
