package legacy

fun direct(): Int = 1 //#direct

fun twice(block: () -> Int): Int = block() + block() //#twice

inline fun inlined(block: () -> Int): Int = block() //#inlined

fun discard(block: () -> Int): Int = 0 //#discard

class Steps {
    private val saved = mutableListOf<() -> Int>()

    fun step(block: () -> Int) { //#step
        saved += block
    }

    fun run(): Int = saved.sumOf { it() } //#run
}

fun interface Task {
    fun execute(): Int
}

abstract class Runner {
    abstract fun launch(block: () -> Int): Int

    open fun relay(block: () -> Int): Int = block()
}

fun inPlace(): Int = 1 //#in-place

fun entryInPlace(): Int = twice { inPlace() } //#entry-in-place

fun nested(): Int = 1 //#nested

fun entryNested(): Int = twice { twice { nested() } } //#entry-nested

fun throughInline(): Int = 1 //#through-inline

fun entryInline(): Int = inlined { throughInline() } //#entry-inline

fun discarded(): Int = 1 //#discarded

fun entryDiscarded(): Int = discard { discarded() } //#entry-discarded

fun discardedDeep(): Int = 1 //#discarded-deep

fun entryDiscardedDeep(): Int = discard { twice { discardedDeep() } }

fun registered(): Int = 1 //#registered

fun register(steps: Steps) { //#register
    steps.step { registered() }
}

fun registeredDeep(): Int = 1 //#registered-deep

fun registerDeep(steps: Steps) {
    steps.step { twice { registeredDeep() } }
}

fun defaulted(): Int = 1 //#defaulted

fun wrapper(block: () -> Int = { defaulted() }): Int = block() //#wrapper

fun entryDefault(): Int = wrapper() //#entry-default

fun unusedDefault(): Int = 1 //#unused-default

fun otherWrapper(block: () -> Int = { unusedDefault() }): Int = block()

fun entryOther(): Int = otherWrapper { 2 }

fun supplied(): Int = 1 //#supplied

fun make(): () -> Int = { supplied() } //#make

fun viaFactory(): Int = twice(make())

fun launched(): Int = 1 //#launched

fun entryAbstract(runner: Runner): Int = runner.launch { launched() } //#entry-abstract

fun relayed(): Int = 1 //#relayed

fun entryOpen(runner: Runner): Int = runner.relay { relayed() }

fun executed(): Int = 1 //#executed

fun asTask(): Task = Task { executed() } //#as-task

fun lazily(): Int = 1 //#lazily

val total: Int by lazy { lazily() } //#total

fun lazilyKept(): Int = 1 //#lazily-kept

val client = lazy { lazilyKept() }

fun lazilyLocal(): Int = 1 //#lazily-local

fun viaLocal(): Int {
    val local by lazy { lazilyLocal() }
    return local
}

fun nothing(): Unit = Unit //#nothing

fun mixed(): Int { //#mixed
    direct()
    return twice { inPlace() } //#mixed-call
}
