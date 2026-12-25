package trees

class Bud {
    fun open(): Int = 1 //#bud-open

    val petals: Int = 1 //#bud-petals

    fun water(): Int = 1 //#bud-water

    var height: Int = 1 //#bud-height

    operator fun plus(other: Int): Int = other //#bud-plus

    operator fun get(index: Int): Int = index //#bud-get

    fun quoted(): Int = 1 //#bud-quoted
}

fun Bud.grown(): Int = 1 //#bud-grown

fun prune(bud: Bud): Int = 1 //#prune-bud

fun prune(text: String): Int = 1 //#prune-text

fun waters(branch: Branch): Int = branch.bud.water() //#kotlin-water

fun measures(branch: Branch): Int = branch.bud.height //#kotlin-height

fun adds(branch: Branch): Int = branch.bud + 1 //#kotlin-plus

fun reads(branch: Branch): Int = branch.bud[0] //#kotlin-get

fun quotes(branch: Branch): () -> Int = branch.bud::quoted //#kotlin-quoted

fun grows(branch: Branch): Int = branch.bud.grown() //#kotlin-grown

fun prunes(branch: Branch): Int = prune(branch.bud) //#kotlin-prune

fun callsJava(branch: Branch): String = branch.leaf.fromKotlin() //#kotlin-java

fun boxes(branch: Branch): Box = Box(branch.leaf) //#kotlin-box
