package legacy

class Basket : Iterable<Int> {
    override fun iterator(): Iterator<Int> = listOf(1).iterator() //#basket-iterator
}

open class Resource : AutoCloseable {
    override fun close() {} //#resource-close
}

class Cell(val size: Int) {
    operator fun get(index: Int): Int = index //#cell-get

    operator fun set(index: Int, value: Int) {} //#cell-set

    operator fun contains(value: Int): Boolean = value == size //#cell-contains

    operator fun compareTo(other: Cell): Int = size - other.size //#cell-compare

    operator fun dec(): Cell = this //#cell-dec

    operator fun unaryPlus(): Int = size //#cell-plus

    override fun equals(other: Any?): Boolean = other is Cell //#cell-equals

    override fun hashCode(): Int = size
}

fun cells(cell: Cell, other: Cell): Int {
    var moving = cell
    cell[1] += 2 //#cell-compound
    cell[2]++ //#cell-increment
    moving-- //#cell-decrement
    val outside = 3 !in cell //#cell-not-in
    val inside = when (4) { in cell -> 1; else -> 2 } //#cell-when-in
    val different = cell != other //#cell-different
    val matched = when (cell) { other -> 1; else -> 2 } //#cell-when-equals
    val least = cell >= other //#cell-at-least
    return +cell + inside + matched + if (outside && different && least) 1 else moving.size //#cell-unary-plus
}

fun cellOrNull(cell: Cell?): Int = when (cell) { null -> 1; else -> 2 } //#cell-or-null

fun cellVariable(cell: Cell, other: Cell): Int = when (val kept = cell) { other -> kept.size; else -> 2 } //#cell-when-variable
