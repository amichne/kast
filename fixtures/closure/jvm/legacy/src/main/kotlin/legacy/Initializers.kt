package legacy

class Started { //#started
    val value: Int = beforeStart() //#started-value

    init {
        inStart() //#started-init
    }

    val slot: Int by Kept(inSlot()) //#started-slot

    val later: Int by lazy { inLazy() } //#started-later

    val labeled: Int by lazy(initializer = saved@{ inLabeled() }) //#started-labeled

    val placed: Int = placedBy { inPlaced() } //#started-placed

    val stored: Lazy<Int> = lazy { inStored() } //#started-stored
}

fun placedBy(action: () -> Int): Int = action()

fun inPlaced(): Int = 1 //#in-placed

fun inStored(): Int = 1 //#in-stored

class Kept(private val kept: Int) {
    operator fun getValue(owner: Any?, property: Any?): Int = kept
}

fun beforeStart(): Int = 1 //#before-start

fun inStart(): Int = 1 //#in-start

fun inSlot(): Int = 1 //#in-slot

fun inLazy(): Int = 1 //#in-lazy

fun inLabeled(): Int = 1 //#in-labeled

fun starts(): Started = Started() //#starts

fun readsLater(): Int = Started().later //#reads-later

object Holder {
    val held: Int = inObject() //#held
}

fun inObject(): Int = 1 //#in-object

fun literal(): Any = object { val value: Int = inLiteral() } //#literal

fun inLiteral(): Int = 1 //#in-literal
