package sample

interface Shape {
    fun area(scale: Int): Int

    fun label(): String
}

class Square(private val side: Int) : Shape {
    constructor(text: String) : this(text.length)

    override fun area(scale: Int): Int = side * side * scale

    override fun label(): String = "square"
}

abstract class Tagged {
    abstract fun label(): String
}

fun measure(shape: Shape): Int = shape.area(2)

fun build(): List<Shape> =
    listOf(
        Square(3),
        Square("four"),
    )

fun describe(): String = build().first().label() + Square(1).label()

var unitSize: Int = 2

fun scaled(): Int {
    unitSize = 3
    return unitSize * 4
}
